package com.aquacare.iotdevice.application;

import com.aquacare.common.security.AquaCareRole;
import com.aquacare.common.security.AuthenticatedPrincipal;
import com.aquacare.common.security.PondOwnershipClient;
import com.aquacare.common.web.CorrelationIdContext;
import com.aquacare.iotdevice.IotProperties;
import com.aquacare.iotdevice.domain.DeviceMac;
import com.aquacare.iotdevice.domain.DeviceRuntimeState;
import com.aquacare.iotdevice.domain.FirmwareRelease;
import com.aquacare.iotdevice.domain.OtaJob;
import com.aquacare.iotdevice.domain.OtaJobStatus;
import com.aquacare.iotdevice.domain.OtaProgressPayload;
import com.aquacare.iotdevice.domain.TargetMcu;
import com.aquacare.iotdevice.infrastructure.DeviceOutboxPublisher;
import com.aquacare.iotdevice.infrastructure.DeviceRuntimeStateRepository;
import com.aquacare.iotdevice.infrastructure.FirmwareReleaseRepository;
import com.aquacare.iotdevice.infrastructure.FirmwareSignatureVerifier;
import com.aquacare.iotdevice.infrastructure.FirmwareStorage;
import com.aquacare.iotdevice.infrastructure.MqttCommandPublisher;
import com.aquacare.iotdevice.infrastructure.OtaDownloadTokenService;
import com.aquacare.iotdevice.infrastructure.OtaJobRepository;
import com.aquacare.iotdevice.infrastructure.StepUpTokenVerifier;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Điều phối phát hành firmware đã ký (ADMIN + step-up), tạo tác vụ OTA (chủ ao), cấp URL tải gói
 * HMAC có hạn, xử lý tiến trình MQTT/WebSocket, cập nhật phiên bản ESP32/STM32 và quét timeout
 * (SRS FR-DEV-003, NFR-SEC-003, NFR-SEC-004, OOP-57).
 */
@Service
public class OtaService {

  public static final String ERROR_OTA_TIMEOUT = "OTA_TIMEOUT";
  public static final String ERROR_DEVICE_OFFLINE = "DEVICE_OFFLINE";
  public static final String ERROR_MQTT_PUBLISH_FAILED = "MQTT_PUBLISH_FAILED";

  private static final String TIMEOUT_DETAIL =
      "Quá thời gian chờ phản hồi OTA từ thiết bị.";
  private static final String OFFLINE_DETAIL =
      "Thiết bị mất kết nối trong quá trình cập nhật OTA.";
  private static final String MQTT_ERROR_DETAIL =
      "Không thể gửi lệnh OTA xuống broker MQTT.";

  private static final Logger LOG = LoggerFactory.getLogger(OtaService.class);

  private final FirmwareReleaseRepository releaseRepository;
  private final OtaJobRepository otaJobRepository;
  private final DeviceRuntimeStateRepository stateRepository;
  private final FirmwareStorage firmwareStorage;
  private final FirmwareSignatureVerifier signatureVerifier;
  private final OtaDownloadTokenService downloadTokenService;
  private final StepUpTokenVerifier stepUpTokenVerifier;
  private final FeedingActivityProvider feedingActivityProvider;
  private final PondOwnershipClient pondOwnershipClient;
  private final DeviceOutboxPublisher outboxPublisher;
  private final MqttCommandPublisher mqttCommandPublisher;
  private final LiveTelemetryHub liveHub;
  private final IotProperties properties;
  private final TransactionTemplate transactionTemplate;
  private final Clock clock;

  public OtaService(
      FirmwareReleaseRepository releaseRepository,
      OtaJobRepository otaJobRepository,
      DeviceRuntimeStateRepository stateRepository,
      FirmwareStorage firmwareStorage,
      FirmwareSignatureVerifier signatureVerifier,
      OtaDownloadTokenService downloadTokenService,
      StepUpTokenVerifier stepUpTokenVerifier,
      FeedingActivityProvider feedingActivityProvider,
      PondOwnershipClient pondOwnershipClient,
      DeviceOutboxPublisher outboxPublisher,
      MqttCommandPublisher mqttCommandPublisher,
      LiveTelemetryHub liveHub,
      IotProperties properties,
      TransactionTemplate transactionTemplate,
      Clock clock) {
    this.releaseRepository = releaseRepository;
    this.otaJobRepository = otaJobRepository;
    this.stateRepository = stateRepository;
    this.firmwareStorage = firmwareStorage;
    this.signatureVerifier = signatureVerifier;
    this.downloadTokenService = downloadTokenService;
    this.stepUpTokenVerifier = stepUpTokenVerifier;
    this.feedingActivityProvider = feedingActivityProvider;
    this.pondOwnershipClient = pondOwnershipClient;
    this.outboxPublisher = outboxPublisher;
    this.mqttCommandPublisher = mqttCommandPublisher;
    this.liveHub = liveHub;
    this.properties = properties;
    this.transactionTemplate = transactionTemplate;
    this.clock = clock;
  }

  public record OtaJobView(OtaJob job, String esp32FwVersion, String stm32FwVersion) {}

  public record FirmwareDownloadHandle(
      FirmwareRelease release, Path filePath, long sizeBytes) {}

  private record PreparedOtaDispatch(
      OtaJob job,
      String downloadUrl,
      long sizeBytes,
      String sha256,
      String esp32FwVersion,
      String stm32FwVersion) {}

  private record ProgressUpdateOutcome(
      OtaJob job,
      DeviceRuntimeState updatedState,
      boolean versionsChanged) {}

  @Transactional(readOnly = true)
  public List<FirmwareRelease> listReleases(TargetMcu targetMcu) {
    return releaseRepository.findPublished(targetMcu);
  }

  /**
   * ADMIN phát hành gói firmware đã ký sau khi xác minh {@code X-Step-Up-Token} ({@code
   * purpose=OTA_RELEASE}), xác minh chữ ký bằng khóa công khai và tính SHA-256.
   */
  public FirmwareRelease publishRelease(
      String rawVersionTag,
      TargetMcu targetMcu,
      String rawReleaseNotes,
      InputStream firmwareStream,
      AuthenticatedPrincipal principal,
      String stepUpToken) {
    if (principal.role() != AquaCareRole.ADMIN) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "FORBIDDEN",
          "Chỉ ADMIN mới được phát hành bản firmware mới.");
    }
    stepUpTokenVerifier.verifyOtaReleaseStepUp(stepUpToken, principal.userId());

    String versionTag = validateVersionTag(rawVersionTag);
    String releaseNotes = validateReleaseNotes(rawReleaseNotes);
    if (firmwareStream == null) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "EMPTY_FIRMWARE",
          "Thiếu tệp nhị phân firmware đã ký.");
    }

    Path tempFile = firmwareStorage.stageUpload(firmwareStream);
    UUID releaseId = UUID.randomUUID();
    boolean committedToStorage = false;
    try {
      FirmwareSignatureVerifier.VerificationResult verification =
          signatureVerifier.verifyAndHash(tempFile);
      if (releaseRepository.existsByVersionAndTarget(versionTag, targetMcu)) {
        throw new OtaException(
            HttpStatus.CONFLICT,
            "VERSION_ALREADY_EXISTS",
            "Phiên bản " + versionTag + " cho " + targetMcu.name() + " đã tồn tại.");
      }

      String storageRef = firmwareStorage.commitRelease(releaseId, tempFile);
      committedToStorage = true;

      Instant now = clock.instant();
      FirmwareRelease release =
          new FirmwareRelease(
              releaseId,
              versionTag,
              targetMcu,
              releaseNotes,
              storageRef,
              verification.sha256Hex(),
              verification.sizeBytes(),
              verification.signatureAlgo(),
              true,
              principal.userId(),
              now);
      try {
        transactionTemplate.executeWithoutResult(
            status -> {
              releaseRepository.insert(release);
              outboxPublisher.appendOtaReleasedAudit(
                  release.id(),
                  principal.userId(),
                  release.versionTag(),
                  release.targetMcu().name(),
                  release.sha256Checksum(),
                  release.sizeBytes(),
                  release.signatureAlgo(),
                  now);
            });
      } catch (DuplicateKeyException ex) {
        firmwareStorage.deleteReleaseQuietly(releaseId);
        throw new OtaException(
            HttpStatus.CONFLICT,
            "VERSION_ALREADY_EXISTS",
            "Phiên bản " + versionTag + " cho " + targetMcu.name() + " đã tồn tại.");
      } catch (RuntimeException ex) {
        firmwareStorage.deleteReleaseQuietly(releaseId);
        throw ex;
      }

      LOG.info(
          "Đã phát hành firmware releaseId={} version={} targetMcu={} sha256={} size={}",
          release.id(),
          release.versionTag(),
          release.targetMcu(),
          release.sha256Checksum(),
          release.sizeBytes());
      return release;
    } finally {
      if (!committedToStorage) {
        firmwareStorage.deleteQuietly(tempFile);
      }
    }
  }

  /**
   * Chủ ao ({@code CUSTOMER}) kích hoạt cập nhật OTA cho bo mạch thuộc ao của mình. Lưu bản ghi
   * {@code PENDING} và audit {@code OTA_TRIGGERED} trước khi phát lệnh MQTT QoS 1.
   */
  public OtaJobView triggerOtaJob(
      DeviceMac mac, UUID releaseId, AuthenticatedPrincipal principal) {
    if (principal.role() != AquaCareRole.CUSTOMER) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "FORBIDDEN",
          "Chỉ chủ ao mới được kích hoạt cập nhật OTA cho thiết bị của mình.");
    }
    DeviceRuntimeState initialState =
        stateRepository
            .findByMac(mac.compact())
            .filter(state -> state.logicalPondId() != null)
            .orElseThrow(
                () ->
                    new OtaException(
                        HttpStatus.NOT_FOUND,
                        "DEVICE_NOT_FOUND",
                        "Không tìm thấy thiết bị đã gắn ao với địa chỉ MAC này."));

    UUID expectedPondId = initialState.logicalPondId();
    if (!pondOwnershipClient.isOwner(
        expectedPondId, principal.userId(), principal.jwt().getTokenValue())) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "FORBIDDEN",
          "Tài khoản không phải chủ sở hữu thiết bị này.");
    }

    FirmwareRelease release =
        releaseRepository
            .findPublishedById(releaseId)
            .orElseThrow(
                () ->
                    new OtaException(
                        HttpStatus.NOT_FOUND,
                        "RELEASE_NOT_FOUND",
                        "Không tìm thấy bản firmware đã phát hành."));

    PreparedOtaDispatch prepared =
        transactionTemplate.execute(
            status -> prepareTriggerOtaTx(mac, expectedPondId, release, principal.userId()));
    if (prepared == null) {
      throw new IllegalStateException("Không khởi tạo được tác vụ OTA");
    }

    OtaJob job = prepared.job();
    // Phát PENDING ngay sau commit, trước khi gửi lệnh xuống broker, để đảm bảo WebSocket không
    // bao giờ nhận PENDING sau một bản tin tiến trình mới hơn (ví dụ DOWNLOADING).
    liveHub.publishOtaProgress(
        job.logicalPondId(),
        OtaProgressEvent.from(job, prepared.esp32FwVersion(), prepared.stm32FwVersion()));
    try {
      mqttCommandPublisher.publishOtaCommand(
          job.deviceMac(),
          job.commandId(),
          job.id(),
          prepared.downloadUrl(),
          prepared.sha256(),
          job.targetMcu(),
          job.versionTag(),
          prepared.sizeBytes(),
          job.downloadExpiresAt());
    } catch (RuntimeException ex) {
      LOG.error(
          "Không thể gửi lệnh OTA jobId={} tới MAC {}: {}",
          job.id(),
          job.colonMac(),
          ex.getMessage());
      Instant failedAt = clock.instant();
      otaJobRepository
          .markFailedIfActive(job.id(), ERROR_MQTT_PUBLISH_FAILED, MQTT_ERROR_DETAIL, failedAt)
          .ifPresent(
              failed ->
                  liveHub.publishOtaProgress(
                      failed.logicalPondId(),
                      OtaProgressEvent.from(
                          failed, prepared.esp32FwVersion(), prepared.stm32FwVersion())));
      throw new OtaException(
          HttpStatus.SERVICE_UNAVAILABLE,
          "MQTT_UNAVAILABLE",
          "Không thể gửi lệnh OTA tới thiết bị lúc này. Vui lòng thử lại.");
    }

    return new OtaJobView(job, prepared.esp32FwVersion(), prepared.stm32FwVersion());
  }

  private PreparedOtaDispatch prepareTriggerOtaTx(
      DeviceMac mac, UUID expectedPondId, FirmwareRelease release, UUID actorUserId) {
    DeviceRuntimeState state =
        stateRepository
            .findByMacForUpdate(mac.compact())
            .filter(current -> expectedPondId.equals(current.logicalPondId()))
            .orElseThrow(
                () ->
                    new OtaException(
                        HttpStatus.CONFLICT,
                        "DEVICE_BINDING_CHANGED",
                        "Liên kết giữa thiết bị và ao vừa thay đổi. Vui lòng thử lại."));

    if (!state.online()) {
      throw new OtaException(
          HttpStatus.CONFLICT,
          "DEVICE_OFFLINE",
          "Thiết bị đang ngoại tuyến. Chỉ có thể cập nhật OTA khi thiết bị Online.");
    }
    if (feedingActivityProvider.isFeedingActive(state.deviceMac(), expectedPondId)) {
      throw new OtaException(
          HttpStatus.CONFLICT,
          "DEVICE_FEEDING_ACTIVE",
          "Thiết bị đang trong xung xả thức ăn. Vui lòng chờ hoàn tất trước khi cập nhật OTA.");
    }
    if (otaJobRepository.hasActiveJob(state.deviceMac())) {
      throw new OtaException(
          HttpStatus.CONFLICT,
          "OTA_JOB_ALREADY_ACTIVE",
          "Thiết bị đang có một tác vụ cập nhật OTA khác chưa kết thúc.");
    }

    Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
    UUID jobId = UUID.randomUUID();
    String commandId = UUID.randomUUID().toString();
    Instant expiresAt = now.plus(properties.ota().jobTimeout());
    Instant rawDownloadExpiresAt =
        now.plus(properties.ota().downloadTokenTtl()).truncatedTo(ChronoUnit.SECONDS);
    // Token tải gói có độ phân giải giây; không cấp hạn tải vượt quá deadline của tác vụ OTA.
    Instant expiresAtSeconds = expiresAt.truncatedTo(ChronoUnit.SECONDS);
    Instant downloadExpiresAt =
        rawDownloadExpiresAt.isAfter(expiresAtSeconds) ? expiresAtSeconds : rawDownloadExpiresAt;
    if (!downloadExpiresAt.isAfter(now)) {
      downloadExpiresAt = rawDownloadExpiresAt.isAfter(expiresAt) ? expiresAt : rawDownloadExpiresAt;
    }
    String downloadUrl =
        downloadTokenService.buildSignedDownloadUrl(
            release.id(), jobId, state.deviceMac(), downloadExpiresAt);
    String correlationId = CorrelationIdContext.current().orElse(commandId);

    OtaJob job =
        new OtaJob(
            jobId,
            state.deviceMac(),
            expectedPondId,
            release.id(),
            commandId,
            release.targetMcu(),
            release.versionTag(),
            OtaJobStatus.PENDING,
            0,
            null,
            null,
            actorUserId,
            correlationId,
            downloadExpiresAt,
            expiresAt,
            now,
            now,
            null);
    try {
      otaJobRepository.insert(job);
    } catch (DuplicateKeyException ex) {
      throw new OtaException(
          HttpStatus.CONFLICT,
          "OTA_JOB_ALREADY_ACTIVE",
          "Thiết bị đang có một tác vụ cập nhật OTA khác chưa kết thúc.");
    }

    outboxPublisher.appendOtaTriggeredAudit(
        job.id(),
        job.commandId(),
        job.logicalPondId(),
        job.colonMac(),
        release.id(),
        release.versionTag(),
        release.targetMcu().name(),
        actorUserId,
        now);

    return new PreparedOtaDispatch(
        job,
        downloadUrl,
        release.sizeBytes(),
        release.sha256Checksum(),
        state.currentFwVersion(),
        state.stm32FwVersion());
  }

  @Transactional(readOnly = true)
  public OtaJobView getOtaJob(DeviceMac mac, UUID jobId, AuthenticatedPrincipal principal) {
    if (principal.role() != AquaCareRole.CUSTOMER && principal.role() != AquaCareRole.ADMIN) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "FORBIDDEN",
          "Tài khoản không có quyền xem thông tin OTA của thiết bị này.");
    }
    OtaJob job =
        otaJobRepository
            .findByIdAndMac(jobId, mac.compact())
            .orElseThrow(
                () ->
                    new OtaException(
                        HttpStatus.NOT_FOUND,
                        "OTA_JOB_NOT_FOUND",
                        "Không tìm thấy tác vụ OTA trên thiết bị này."));
    // Ràng buộc quyền đọc CUSTOMER với chính ao lưu trên job (không theo chủ hiện tại của MAC).
    if (principal.role() == AquaCareRole.CUSTOMER
        && !pondOwnershipClient.isOwner(
            job.logicalPondId(), principal.userId(), principal.jwt().getTokenValue())) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "FORBIDDEN",
          "Tài khoản không phải chủ sở hữu ao của tác vụ OTA này.");
    }
    DeviceRuntimeState state = stateRepository.findByMac(mac.compact()).orElse(null);
    boolean exposeCurrentVersions =
        state != null
            && (principal.role() == AquaCareRole.ADMIN
                || job.logicalPondId().equals(state.logicalPondId()));
    String esp32Fw = exposeCurrentVersions ? state.currentFwVersion() : null;
    String stm32Fw = exposeCurrentVersions ? state.stm32FwVersion() : null;
    return new OtaJobView(job, esp32Fw, stm32Fw);
  }

  @Transactional(readOnly = true)
  public DeviceRuntimeState getDeviceFirmwareInfo(
      DeviceMac mac, AuthenticatedPrincipal principal) {
    return requireDeviceReadAccess(mac, principal);
  }

  @Transactional(readOnly = true)
  public FirmwareDownloadHandle prepareFirmwareDownload(UUID releaseId, String rawToken) {
    OtaDownloadTokenService.DownloadClaims claims = downloadTokenService.verify(rawToken);
    if (!claims.releaseId().equals(releaseId)) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "DOWNLOAD_SCOPE_MISMATCH",
          "Mã tải gói không khớp với bản firmware được yêu cầu.");
    }
    OtaJob job =
        otaJobRepository
            .findByIdAndMac(claims.jobId(), claims.deviceMac())
            .filter(found -> found.releaseId().equals(releaseId))
            .orElseThrow(
                () ->
                    new OtaException(
                        HttpStatus.FORBIDDEN,
                        "DOWNLOAD_SCOPE_MISMATCH",
                        "Mã tải gói không hợp lệ cho tác vụ OTA này."));
    if (!job.status().isActive()) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "DOWNLOAD_JOB_CLOSED",
          "Tác vụ OTA này đã kết thúc, không thể tải lại gói firmware.");
    }
    Instant now = clock.instant();
    if (job.isDownloadExpiredAt(now) || job.isExpiredAt(now)) {
      throw new OtaException(
          HttpStatus.UNAUTHORIZED,
          "DOWNLOAD_TOKEN_EXPIRED",
          "Đường dẫn tải gói firmware đã hết hạn.");
    }
    FirmwareRelease release =
        releaseRepository
            .findPublishedById(releaseId)
            .orElseThrow(
                () ->
                    new OtaException(
                        HttpStatus.NOT_FOUND,
                        "RELEASE_NOT_FOUND",
                        "Không tìm thấy bản firmware đã phát hành."));
    Path filePath = firmwareStorage.resolveExistingRelease(releaseId);
    return new FirmwareDownloadHandle(release, filePath, release.sizeBytes());
  }

  @Transactional
  public void handleProgress(String compactMac, OtaProgressPayload payload) {
    OtaJob existing =
        otaJobRepository.findByIdAndMacForUpdate(payload.jobId(), compactMac).orElse(null);
    if (existing == null) {
      LOG.warn("Bỏ ota-progress không khớp MAC={} jobId={}", compactMac, payload.jobId());
      return;
    }
    if (payload.commandId() != null && !payload.commandId().equals(existing.commandId())) {
      LOG.warn(
          "Bỏ ota-progress sai commandId jobId={} expected={} actual={}",
          existing.id(),
          existing.commandId(),
          payload.commandId());
      return;
    }
    if (existing.status().isTerminal()) {
      LOG.debug(
          "Bỏ ota-progress sau khi job đã kết thúc jobId={} current={} incoming={}",
          existing.id(),
          existing.status(),
          payload.status());
      return;
    }

    Instant now = clock.instant();
    // Kiểm tra deadline khi đang giữ khóa dòng FOR UPDATE, dùng cùng quy tắc hết hạn với tải gói.
    if (existing.isExpiredAt(now)) {
      OtaJob timedOut =
          otaJobRepository.updateState(
              existing.id(),
              OtaJobStatus.FAILED,
              existing.progressPercent(),
              ERROR_OTA_TIMEOUT,
              TIMEOUT_DETAIL,
              now,
              now);
      DeviceRuntimeState state = stateRepository.findByMac(compactMac).orElse(null);
      String esp32Fw = state == null ? null : state.currentFwVersion();
      String stm32Fw = state == null ? null : state.stm32FwVersion();
      afterCommit(
          () ->
              liveHub.publishOtaProgress(
                  timedOut.logicalPondId(), OtaProgressEvent.from(timedOut, esp32Fw, stm32Fw)));
      LOG.warn(
          "Bỏ ota-progress đến sau deadline jobId={} incoming={} expiresAt={} now={}",
          existing.id(),
          payload.status(),
          existing.expiresAt(),
          now);
      return;
    }

    if (!existing.status().canTransitionTo(payload.status())) {
      LOG.debug(
          "Bỏ ota-progress lùi bước jobId={} current={} incoming={}",
          existing.id(),
          existing.status(),
          payload.status());
      return;
    }

    int nextProgress = resolveProgressPercent(existing, payload);
    String nextErrorCode =
        payload.status() == OtaJobStatus.SUCCEEDED
            ? null
            : (payload.errorCode() != null ? payload.errorCode() : existing.errorCode());
    String nextDetail = payload.detail() != null ? payload.detail() : existing.detail();
    Instant completedAt = payload.status().isTerminal() ? now : null;

    OtaJob updatedJob =
        otaJobRepository.updateState(
            existing.id(),
            payload.status(),
            nextProgress,
            nextErrorCode,
            nextDetail,
            now,
            completedAt);

    boolean versionsChanged = false;
    DeviceRuntimeState state = stateRepository.findByMac(compactMac).orElse(null);
    if (payload.status() == OtaJobStatus.SUCCEEDED
        && (payload.esp32FwVersion() != null || payload.stm32FwVersion() != null)) {
      state =
          stateRepository.updateFirmwareVersions(
              compactMac, payload.esp32FwVersion(), payload.stm32FwVersion(), now);
      versionsChanged = true;
    }

    ProgressUpdateOutcome outcome = new ProgressUpdateOutcome(updatedJob, state, versionsChanged);
    afterCommit(
        () -> {
          String esp32Fw = outcome.updatedState() == null
              ? payload.esp32FwVersion() : outcome.updatedState().currentFwVersion();
          String stm32Fw = outcome.updatedState() == null
              ? payload.stm32FwVersion() : outcome.updatedState().stm32FwVersion();
          liveHub.publishOtaProgress(
              outcome.job().logicalPondId(),
              OtaProgressEvent.from(outcome.job(), esp32Fw, stm32Fw));
          if (outcome.versionsChanged()
              && outcome.updatedState() != null
              && outcome.updatedState().logicalPondId() != null) {
            liveHub.publishDeviceStatus(
                outcome.updatedState().logicalPondId(),
                DeviceStatusSnapshot.from(outcome.updatedState()));
          }
        });
  }

  @Transactional
  public List<OtaJob> processTimedOutJobs() {
    Instant now = clock.instant();
    List<OtaJob> failed =
        otaJobRepository.failExpiredJobs(now, ERROR_OTA_TIMEOUT, TIMEOUT_DETAIL);
    for (OtaJob job : failed) {
      DeviceRuntimeState state = stateRepository.findByMac(job.deviceMac()).orElse(null);
      String esp32Fw = state == null ? null : state.currentFwVersion();
      String stm32Fw = state == null ? null : state.stm32FwVersion();
      afterCommit(
          () ->
              liveHub.publishOtaProgress(
                  job.logicalPondId(), OtaProgressEvent.from(job, esp32Fw, stm32Fw)));
      LOG.warn("Tác vụ OTA jobId={} trên MAC {} quá hạn chờ", job.id(), job.colonMac());
    }
    return failed;
  }

  @Transactional
  public void failActiveJobsOnDeviceOffline(String compactMac, Instant now) {
    List<OtaJob> failed =
        otaJobRepository.failPreRebootJobsOnOffline(
            compactMac, now, ERROR_DEVICE_OFFLINE, OFFLINE_DETAIL);
    if (failed.isEmpty()) {
      return;
    }
    DeviceRuntimeState state = stateRepository.findByMac(compactMac).orElse(null);
    String esp32Fw = state == null ? null : state.currentFwVersion();
    String stm32Fw = state == null ? null : state.stm32FwVersion();
    for (OtaJob job : failed) {
      afterCommit(
          () ->
              liveHub.publishOtaProgress(
                  job.logicalPondId(), OtaProgressEvent.from(job, esp32Fw, stm32Fw)));
      LOG.warn(
          "Đánh dấu thất bại tác vụ OTA jobId={} do MAC {} chuyển sang OFFLINE",
          job.id(),
          job.colonMac());
    }
  }

  private DeviceRuntimeState requireDeviceReadAccess(
      DeviceMac mac, AuthenticatedPrincipal principal) {
    if (principal.role() != AquaCareRole.CUSTOMER && principal.role() != AquaCareRole.ADMIN) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "FORBIDDEN",
          "Tài khoản không có quyền xem thông tin OTA của thiết bị này.");
    }
    DeviceRuntimeState state =
        stateRepository
            .findByMac(mac.compact())
            .orElseThrow(
                () ->
                    new OtaException(
                        HttpStatus.NOT_FOUND,
                        "DEVICE_NOT_FOUND",
                        "Không tìm thấy thiết bị với địa chỉ MAC này."));
    if (principal.role() == AquaCareRole.CUSTOMER) {
      if (state.logicalPondId() == null) {
        throw new OtaException(
            HttpStatus.NOT_FOUND,
            "DEVICE_NOT_FOUND",
            "Không tìm thấy thiết bị đã gắn ao với địa chỉ MAC này.");
      }
      if (!pondOwnershipClient.isOwner(
          state.logicalPondId(), principal.userId(), principal.jwt().getTokenValue())) {
        throw new OtaException(
            HttpStatus.FORBIDDEN,
            "FORBIDDEN",
            "Tài khoản không phải chủ sở hữu thiết bị này.");
      }
    }
    return state;
  }

  private static int resolveProgressPercent(OtaJob existing, OtaProgressPayload payload) {
    if (payload.status() == OtaJobStatus.SUCCEEDED) {
      return 100;
    }
    if (payload.progressPercent() == null) {
      return existing.progressPercent();
    }
    return Math.max(existing.progressPercent(), payload.progressPercent());
  }

  private static String validateVersionTag(String raw) {
    try {
      return FirmwareRelease.validateVersionTag(raw);
    } catch (IllegalArgumentException ex) {
      throw new OtaException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", ex.getMessage());
    }
  }

  private static String validateReleaseNotes(String raw) {
    try {
      return FirmwareRelease.validateReleaseNotes(raw);
    } catch (IllegalArgumentException ex) {
      throw new OtaException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", ex.getMessage());
    }
  }

  private static void afterCommit(Runnable action) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              action.run();
            }
          });
    } else {
      action.run();
    }
  }
}
