package com.aquacare.pondconfig.application;

import com.aquacare.pondconfig.domain.Camera;
import com.aquacare.pondconfig.domain.CameraCode;
import com.aquacare.pondconfig.domain.CameraRepository;
import com.aquacare.pondconfig.domain.Pond;
import com.aquacare.pondconfig.domain.PondRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service managing the Admin camera catalog: issuing camera codes with one-time
 * BCrypt-hashed publish keys, rotating keys, revoking cameras (atomically unbinding any pond),
 * and listing camera status without ever exposing secrets (OOP-54, FR-FEED-005).
 */
@Service
public class CameraService {

  private static final Logger LOGGER = LoggerFactory.getLogger(CameraService.class);
  private static final int MAX_GENERATION_ATTEMPTS = 16;

  private final CameraRepository cameraRepository;
  private final PondRepository pondRepository;
  private final CameraPublishKeyGenerator keyGenerator;
  private final CameraPublishKeyHasher keyHasher;

  public CameraService(
      CameraRepository cameraRepository,
      PondRepository pondRepository,
      CameraPublishKeyGenerator keyGenerator,
      CameraPublishKeyHasher keyHasher) {
    this.cameraRepository = cameraRepository;
    this.pondRepository = pondRepository;
    this.keyGenerator = keyGenerator;
    this.keyHasher = keyHasher;
  }

  @Transactional
  public IssuedCameraResult issueCamera(UUID adminUserId, IssueCameraCommand command) {
    String requestedCode = command == null ? null : command.cameraCode();
    String label = command == null ? null : command.label();

    if (requestedCode != null && !CameraCode.isValid(requestedCode)) {
      throw InvalidCameraCodeException.invalidFormat();
    }

    // Generate and BCrypt-hash publish key before acquiring any write lock in the database.
    String rawPublishKey = keyGenerator.generate();
    String publishKeyHash = keyHasher.hash(rawPublishKey);

    String cameraCode;
    if (requestedCode != null) {
      if (cameraRepository.existsById(requestedCode)) {
        throw CameraConflictException.cameraCodeAlreadyExists();
      }
      cameraCode = requestedCode;
    } else {
      cameraCode = generateUniqueCameraCode();
    }

    Instant now = Instant.now();
    Camera camera = new Camera(cameraCode, publishKeyHash, label, adminUserId, now);
    Camera saved = saveCameraAndFlush(camera);
    LOGGER.info("Issued camera {} by admin {}", saved.getCameraCode(), adminUserId);
    return new IssuedCameraResult(toSummary(saved, null), rawPublishKey);
  }

  @Transactional(readOnly = true)
  public List<CameraSummary> listCameras() {
    List<Camera> cameras = cameraRepository.findAllByOrderByCreatedAtDescCameraCodeAsc();
    if (cameras.isEmpty()) {
      return List.of();
    }
    List<String> cameraCodes = cameras.stream().map(Camera::getCameraCode).toList();
    Map<String, UUID> boundPondByCamera =
        pondRepository.findByCameraCodeIn(cameraCodes).stream()
            .filter(Pond::hasCameraBound)
            .collect(Collectors.toMap(Pond::getCameraCode, Pond::getId));
    return cameras.stream()
        .map(camera -> toSummary(camera, boundPondByCamera.get(camera.getCameraCode())))
        .toList();
  }

  @Transactional(readOnly = true)
  public CameraSummary getCamera(String cameraCode) {
    String validCode = requireValidCameraCodeFormat(cameraCode);
    Camera camera =
        cameraRepository
            .findById(validCode)
            .orElseThrow(() -> new CameraNotFoundException(validCode));
    UUID boundPondId = pondRepository.findByCameraCode(validCode).map(Pond::getId).orElse(null);
    return toSummary(camera, boundPondId);
  }

  @Transactional
  public IssuedCameraResult rotatePublishKey(UUID adminUserId, String cameraCode) {
    String validCode = requireValidCameraCodeFormat(cameraCode);

    // Hash replacement key before acquiring the pessimistic write lock on the camera row.
    String rawPublishKey = keyGenerator.generate();
    String publishKeyHash = keyHasher.hash(rawPublishKey);

    Camera camera =
        cameraRepository
            .findByCameraCodeForUpdate(validCode)
            .orElseThrow(() -> new CameraNotFoundException(validCode));
    if (!camera.isActive()) {
      throw CameraConflictException.cameraRevoked();
    }

    Instant now = Instant.now();
    camera.rotateKeyHash(publishKeyHash, now);
    Camera saved = cameraRepository.saveAndFlush(camera);
    UUID boundPondId = pondRepository.findByCameraCode(validCode).map(Pond::getId).orElse(null);
    LOGGER.info("Rotated publish key for camera {} by admin {}", validCode, adminUserId);
    return new IssuedCameraResult(toSummary(saved, boundPondId), rawPublishKey);
  }

  @Transactional
  public CameraSummary revokeCamera(UUID adminUserId, String cameraCode) {
    String validCode = requireValidCameraCodeFormat(cameraCode);
    Camera camera =
        cameraRepository
            .findByCameraCodeForUpdate(validCode)
            .orElseThrow(() -> new CameraNotFoundException(validCode));
    if (!camera.isActive()) {
      return toSummary(camera, null);
    }

    Instant now = Instant.now();
    camera.revoke(now);
    Camera saved = cameraRepository.saveAndFlush(camera);

    Optional<Pond> boundPond = pondRepository.findByCameraCode(validCode);
    if (boundPond.isPresent()) {
      pondRepository
          .findByIdForUpdate(boundPond.get().getId())
          .ifPresent(
              lockedPond -> {
                if (validCode.equals(lockedPond.getCameraCode())) {
                  lockedPond.clearCameraCode(now);
                  pondRepository.saveAndFlush(lockedPond);
                }
              });
    }

    LOGGER.info("Revoked camera {} by admin {}", validCode, adminUserId);
    return toSummary(saved, null);
  }

  private String generateUniqueCameraCode() {
    for (int attempt = 0; attempt < MAX_GENERATION_ATTEMPTS; attempt++) {
      String candidate = CameraCode.generate();
      if (!cameraRepository.existsById(candidate)) {
        return candidate;
      }
    }
    throw new IllegalStateException("Không thể sinh mã camera duy nhất sau nhiều lần thử.");
  }

  private Camera saveCameraAndFlush(Camera camera) {
    try {
      return cameraRepository.saveAndFlush(camera);
    } catch (DataIntegrityViolationException ex) {
      throw DatabaseConstraintTranslator.translate(ex)
          .<RuntimeException>map(mapped -> mapped)
          .orElse(ex);
    }
  }

  private String requireValidCameraCodeFormat(String cameraCode) {
    if (!CameraCode.isValid(cameraCode)) {
      throw InvalidCameraCodeException.invalidFormat();
    }
    return cameraCode;
  }

  private CameraSummary toSummary(Camera camera, UUID boundPondId) {
    return new CameraSummary(
        camera.getCameraCode(),
        camera.getStreamPath(),
        camera.getStatus(),
        camera.getLabel(),
        boundPondId,
        camera.getCreatedAt(),
        camera.getUpdatedAt(),
        camera.getKeyRotatedAt(),
        camera.getRevokedAt());
  }
}
