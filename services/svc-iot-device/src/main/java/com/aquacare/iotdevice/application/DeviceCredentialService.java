package com.aquacare.iotdevice.application;

import com.aquacare.iotdevice.domain.CredentialChangeType;
import com.aquacare.iotdevice.domain.DeviceMac;
import com.aquacare.iotdevice.domain.DeviceMqttCredential;
import com.aquacare.iotdevice.domain.DeviceMqttCredentialStatus;
import com.aquacare.iotdevice.infrastructure.DeviceMqttCredentialRepository;
import com.aquacare.iotdevice.infrastructure.DeviceOutboxPublisher;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Dịch vụ quản lý vòng đời tài khoản MQTT động theo từng MAC thiết bị qua Mosquitto Dynamic
 * Security (OOP-52).
 */
@Service
public class DeviceCredentialService {

  private static final Logger LOG = LoggerFactory.getLogger(DeviceCredentialService.class);
  private static final int MAX_FIRST_CONNECTED_CACHE_SIZE = 10_000;

  private static final String AUDIT_ACTION_ISSUED = "MQTT_CREDENTIAL_ISSUED";
  private static final String AUDIT_ACTION_REISSUED = "MQTT_CREDENTIAL_REISSUED";
  private static final String AUDIT_ACTION_REVOKED = "MQTT_CREDENTIAL_REVOKED";

  private final DeviceMqttCredentialRepository repository;
  private final MosquittoDynsecGateway dynsecGateway;
  private final MqttPasswordGenerator passwordGenerator;
  private final DeviceOutboxPublisher outboxPublisher;
  private final Clock clock;
  private final Set<String> firstConnectedCache = ConcurrentHashMap.newKeySet();

  public DeviceCredentialService(
      DeviceMqttCredentialRepository repository,
      MosquittoDynsecGateway dynsecGateway,
      MqttPasswordGenerator passwordGenerator,
      DeviceOutboxPublisher outboxPublisher,
      Clock clock) {
    this.repository = repository;
    this.dynsecGateway = dynsecGateway;
    this.passwordGenerator = passwordGenerator;
    this.outboxPublisher = outboxPublisher;
    this.clock = clock;
  }

  /**
   * Cấp mới hoặc cấp lại tài khoản MQTT động cho địa chỉ MAC. Broker được đồng bộ trước khi ghi
   * CSDL để khi broker gặp sự cố ({@code 503 MQTT_BROKER_UNAVAILABLE}) giao dịch CSDL rollback sạch
   * sẽ và quản trị viên có thể thử lại ngay.
   */
  @Transactional
  public IssuedCredentialResult issueOrReissueCredential(
      DeviceMac mac, boolean reissue, UUID actorUserId) {
    Objects.requireNonNull(mac, "mac must not be null");
    Objects.requireNonNull(actorUserId, "actorUserId must not be null");

    String compactMac = mac.compact();
    repository.acquireMacLock(compactMac);
    Optional<DeviceMqttCredential> existing = repository.findByMac(compactMac);

    if (!reissue && existing.isPresent()) {
      throw new DeviceCredentialException(
          HttpStatus.CONFLICT,
          "CREDENTIAL_ALREADY_EXISTS",
          "Thiết bị "
              + mac.colonSeparated()
              + " đã có tài khoản MQTT. Truyền reissue=true để cấp lại mật khẩu mới.");
    }
    if (reissue && existing.isEmpty()) {
      throw new DeviceCredentialException(
          HttpStatus.NOT_FOUND,
          "CREDENTIAL_NOT_FOUND",
          "Không tìm thấy tài khoản MQTT cho thiết bị " + mac.colonSeparated() + ".");
    }

    char[] rawPassword = passwordGenerator.generate();
    try {
      String roleName = DeviceMqttCredential.roleNameFor(compactMac);
      if (!reissue) {
        dynsecGateway.createOrRecoverDevice(compactMac, roleName, rawPassword);
      } else {
        dynsecGateway.rotateDevicePassword(compactMac, roleName, rawPassword);
      }

      Instant now = clock.instant();
      DeviceMqttCredential saved;
      if (!reissue) {
        DeviceMqttCredential created =
            new DeviceMqttCredential(
                compactMac,
                compactMac,
                roleName,
                DeviceMqttCredentialStatus.ACTIVE,
                0,
                now,
                actorUserId,
                null,
                null,
                null,
                null,
                null,
                now,
                now);
        saved = repository.insert(created);
      } else {
        saved = repository.updateOnReissue(compactMac, actorUserId, now);
      }

      CredentialChangeType changeType =
          reissue ? CredentialChangeType.REISSUED : CredentialChangeType.ISSUED;
      String auditAction = reissue ? AUDIT_ACTION_REISSUED : AUDIT_ACTION_ISSUED;
      outboxPublisher.appendDeviceCredentialChanged(saved, changeType, actorUserId, now);
      outboxPublisher.appendSensitiveActionPerformed(
          actorUserId, auditAction, buildAuditDetail(saved), now);

      LOG.info(
          "MQTT credential {} for MAC={} role={} rotationCount={} actor={}",
          reissue ? "reissued" : "issued",
          saved.colonMac(),
          saved.roleName(),
          saved.rotationCount(),
          actorUserId);

      return new IssuedCredentialResult(saved, new String(rawPassword), reissue);
    } finally {
      Arrays.fill(rawPassword, '\0');
    }
  }

  /**
   * Thu hồi tài khoản MQTT của thiết bị: vô hiệu hóa trên broker trước rồi mới cập nhật trạng thái
   * {@code REVOKED} và phát sự kiện outbox + kiểm toán trong cùng giao dịch.
   */
  @Transactional
  public DeviceMqttCredential revokeCredential(DeviceMac mac, UUID actorUserId) {
    Objects.requireNonNull(mac, "mac must not be null");
    Objects.requireNonNull(actorUserId, "actorUserId must not be null");

    String compactMac = mac.compact();
    repository.acquireMacLock(compactMac);
    DeviceMqttCredential existing =
        repository
            .findByMac(compactMac)
            .orElseThrow(
                () ->
                    new DeviceCredentialException(
                        HttpStatus.NOT_FOUND,
                        "CREDENTIAL_NOT_FOUND",
                        "Không tìm thấy tài khoản MQTT cho thiết bị "
                            + mac.colonSeparated()
                            + "."));
    if (existing.status() == DeviceMqttCredentialStatus.REVOKED) {
      throw new DeviceCredentialException(
          HttpStatus.CONFLICT,
          "CREDENTIAL_ALREADY_REVOKED",
          "Tài khoản MQTT của thiết bị " + mac.colonSeparated() + " đã bị thu hồi trước đó.");
    }

    dynsecGateway.disableDevice(compactMac);

    Instant now = clock.instant();
    DeviceMqttCredential revoked = repository.updateOnRevoke(compactMac, actorUserId, now);
    outboxPublisher.appendDeviceCredentialChanged(
        revoked, CredentialChangeType.REVOKED, actorUserId, now);
    outboxPublisher.appendSensitiveActionPerformed(
        actorUserId, AUDIT_ACTION_REVOKED, buildAuditDetail(revoked), now);

    LOG.info(
        "MQTT credential revoked for MAC={} role={} actor={}",
        revoked.colonMac(),
        revoked.roleName(),
        actorUserId);
    return revoked;
  }

  /** Truy vấn siêu dữ liệu tài khoản MQTT hiện tại của thiết bị (không bao giờ chứa mật khẩu). */
  @Transactional(readOnly = true)
  public DeviceMqttCredential getCredential(DeviceMac mac) {
    Objects.requireNonNull(mac, "mac must not be null");
    return repository
        .findByMac(mac.compact())
        .orElseThrow(
            () ->
                new DeviceCredentialException(
                    HttpStatus.NOT_FOUND,
                    "CREDENTIAL_NOT_FOUND",
                    "Không tìm thấy tài khoản MQTT cho thiết bị " + mac.colonSeparated() + "."));
  }

  /**
   * Ghi nhận thời điểm kết nối MQTT đầu tiên ({@code first_connected_at}) khi thiết bị gửi bản tin
   * đầu tiên lên broker. Dùng bộ nhớ đệm giới hạn để tránh truy vấn CSDL ở trạng thái ổn định.
   *
   * @return {@code true} nếu vừa cập nhật {@code first_connected_at} lần đầu tiên
   */
  @Transactional
  public boolean recordFirstConnectionIfNeeded(String compactMac) {
    if (!DeviceMac.isValidCompactFormat(compactMac)) {
      return false;
    }
    if (firstConnectedCache.contains(compactMac)) {
      return false;
    }

    Optional<DeviceMqttCredential> newlyConnected =
        repository.markFirstConnectedIfNull(compactMac, clock.instant());
    if (newlyConnected.isPresent()) {
      DeviceMqttCredential credential = newlyConnected.get();
      cacheFirstConnectedAfterCommit(compactMac);
      outboxPublisher.appendDeviceCredentialChanged(
          credential, CredentialChangeType.FIRST_CONNECTED, null, credential.firstConnectedAt());
      LOG.info(
          "Recorded first MQTT connection for MAC={} at {}",
          credential.colonMac(),
          credential.firstConnectedAt());
      return true;
    }

    if (repository.isFirstConnected(compactMac)) {
      cacheFirstConnected(compactMac);
    }
    return false;
  }

  private void cacheFirstConnectedAfterCommit(String compactMac) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              cacheFirstConnected(compactMac);
            }
          });
    } else {
      cacheFirstConnected(compactMac);
    }
  }

  private void cacheFirstConnected(String compactMac) {
    if (firstConnectedCache.size() < MAX_FIRST_CONNECTED_CACHE_SIZE) {
      firstConnectedCache.add(compactMac);
    }
  }

  private static Map<String, Object> buildAuditDetail(DeviceMqttCredential credential) {
    Map<String, Object> detail = new LinkedHashMap<>();
    detail.put("deviceMac", credential.colonMac());
    detail.put("username", credential.mqttUsername());
    detail.put("roleName", credential.roleName());
    detail.put("rotationCount", credential.rotationCount());
    detail.put("status", credential.status().name());
    return detail;
  }

  /**
   * Kết quả cấp mới / cấp lại tài khoản MQTT gồm bản ghi siêu dữ liệu và mật khẩu một lần duy
   * nhất. Phương thức {@link #toString()} che toàn bộ mật khẩu.
   */
  public record IssuedCredentialResult(
      DeviceMqttCredential credential, String password, boolean reissued) {

    @Override
    public String toString() {
      return "IssuedCredentialResult[credential="
          + credential
          + ", password=[REDACTED], reissued="
          + reissued
          + "]";
    }
  }
}
