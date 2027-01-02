package com.aquacare.pondconfig.application;

import com.aquacare.pondconfig.domain.Camera;
import com.aquacare.pondconfig.domain.CameraRepository;
import com.aquacare.pondconfig.infrastructure.CameraProperties;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Authenticates MediaMTX HTTP external auth webhook requests ({@code POST /internal/camera/auth})
 * enforcing strict per-camera stream path isolation ({@code cameras/{cameraCode}}) and BCrypt
 * verification without holding any database transaction during password hashing (OOP-54).
 */
@Service
public class CameraPublishAuthService {

  private static final Logger LOGGER = LoggerFactory.getLogger(CameraPublishAuthService.class);
  private static final Pattern STREAM_PATH_PATTERN =
      Pattern.compile("^cameras/([A-Z0-9][A-Z0-9_-]{2,63})$");

  private final CameraRepository cameraRepository;
  private final CameraPublishKeyHasher keyHasher;
  private final CameraProperties properties;

  public CameraPublishAuthService(
      CameraRepository cameraRepository,
      CameraPublishKeyHasher keyHasher,
      CameraProperties properties) {
    this.cameraRepository = cameraRepository;
    this.keyHasher = keyHasher;
    this.properties = properties;
  }

  public MediaAuthDecision authenticate(MediaAuthRequest request) {
    if (request == null || request.action() == null || request.action().isBlank()) {
      return MediaAuthDecision.FORBIDDEN;
    }

    String action = request.action().trim().toLowerCase(Locale.ROOT);
    boolean allowedAction =
        "publish".equals(action) || ("read".equals(action) && properties.allowPublishKeyRead());
    if (!allowedAction) {
      return MediaAuthDecision.FORBIDDEN;
    }

    if (request.protocol() == null || request.protocol().isBlank()) {
      return MediaAuthDecision.FORBIDDEN;
    }
    String protocol = request.protocol().trim().toLowerCase(Locale.ROOT);
    if (!"rtsp".equals(protocol)) {
      return MediaAuthDecision.FORBIDDEN;
    }

    String path = request.path();
    if (path == null || path.isBlank()) {
      return MediaAuthDecision.FORBIDDEN;
    }
    Matcher pathMatcher = STREAM_PATH_PATTERN.matcher(path);
    if (!pathMatcher.matches()) {
      return MediaAuthDecision.FORBIDDEN;
    }
    String pathCameraCode = pathMatcher.group(1);

    String user = request.user();
    String password = request.password();
    if (user == null || user.isBlank() || password == null || password.isBlank()) {
      return MediaAuthDecision.UNAUTHORIZED;
    }

    if (!pathCameraCode.equals(user)) {
      LOGGER.warn(
          "Rejected camera {} attempt: user '{}' does not match path camera '{}'",
          action,
          user,
          pathCameraCode);
      return MediaAuthDecision.FORBIDDEN;
    }

    Optional<Camera> cameraOpt = cameraRepository.findById(pathCameraCode);
    if (cameraOpt.isEmpty()) {
      return MediaAuthDecision.UNAUTHORIZED;
    }
    Camera camera = cameraOpt.get();
    if (!camera.isActive()) {
      LOGGER.info("Rejected camera {} attempt for revoked camera {}", action, pathCameraCode);
      return MediaAuthDecision.FORBIDDEN;
    }

    if (!keyHasher.matches(password, camera.getPublishKeyHash())) {
      LOGGER.warn("Rejected camera {} attempt with invalid key for {}", action, pathCameraCode);
      return MediaAuthDecision.UNAUTHORIZED;
    }

    return MediaAuthDecision.OK;
  }
}
