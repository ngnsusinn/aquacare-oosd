package com.aquacare.pondconfig.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.aquacare.pondconfig.domain.Camera;
import com.aquacare.pondconfig.domain.CameraRepository;
import com.aquacare.pondconfig.infrastructure.CameraProperties;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CameraPublishAuthServiceTest {

  @Mock private CameraRepository cameraRepository;

  private CameraPublishKeyHasher keyHasher;
  private CameraPublishAuthService authServiceReadEnabled;
  private CameraPublishAuthService authServiceReadDisabled;

  private String keyA;
  private Camera cameraA;
  private Camera cameraB;

  @BeforeEach
  void setUp() {
    keyHasher = new CameraPublishKeyHasher(4);
    authServiceReadEnabled =
        new CameraPublishAuthService(cameraRepository, keyHasher, new CameraProperties(true));
    authServiceReadDisabled =
        new CameraPublishAuthService(cameraRepository, keyHasher, new CameraProperties(false));

    keyA = "key-for-camera-A-super-secret-value-1234567";
    String keyB = "key-for-camera-B-super-secret-value-7654321";
    Instant now = Instant.now();
    cameraA = new Camera("CAM-A001", keyHasher.hash(keyA), "Cam A", UUID.randomUUID(), now);
    cameraB = new Camera("CAM-B002", keyHasher.hash(keyB), "Cam B", UUID.randomUUID(), now);
  }

  @Test
  void missingCredentialsReturns401ToTriggerRtspBasicChallenge() {
    MediaAuthRequest noCreds =
        new MediaAuthRequest("", "", "", "10.0.0.1", "publish", "cameras/CAM-A001", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(noCreds))
        .isEqualTo(MediaAuthDecision.UNAUTHORIZED);
    verifyNoInteractions(cameraRepository);
  }

  @Test
  void validCameraCodeAndKeyOnOwnPathReturns200() {
    when(cameraRepository.findById("CAM-A001")).thenReturn(Optional.of(cameraA));
    MediaAuthRequest req =
        new MediaAuthRequest(
            "CAM-A001", keyA, "", "10.0.0.1", "publish", "cameras/CAM-A001", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(req)).isEqualTo(MediaAuthDecision.OK);
  }

  @Test
  void wrongKeyReturns401() {
    when(cameraRepository.findById("CAM-A001")).thenReturn(Optional.of(cameraA));
    MediaAuthRequest req =
        new MediaAuthRequest(
            "CAM-A001", "wrong-key", "", "10.0.0.1", "publish", "cameras/CAM-A001", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(req)).isEqualTo(MediaAuthDecision.UNAUTHORIZED);
  }

  @Test
  void unknownCameraReturns401() {
    when(cameraRepository.findById("CAM-UNKNOWN")).thenReturn(Optional.empty());
    MediaAuthRequest req =
        new MediaAuthRequest(
            "CAM-UNKNOWN", keyA, "", "10.0.0.1", "publish", "cameras/CAM-UNKNOWN", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(req)).isEqualTo(MediaAuthDecision.UNAUTHORIZED);
  }

  @Test
  void cameraAWithUserCamAOnCameraBPathIsForbidden403() {
    MediaAuthRequest req =
        new MediaAuthRequest(
            "CAM-A001", keyA, "", "10.0.0.1", "publish", "cameras/CAM-B002", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(req)).isEqualTo(MediaAuthDecision.FORBIDDEN);
    verifyNoInteractions(cameraRepository);
  }

  @Test
  void cameraAKeyWithUserCamBOnCameraBPathIsUnauthorized401() {
    when(cameraRepository.findById("CAM-B002")).thenReturn(Optional.of(cameraB));
    MediaAuthRequest req =
        new MediaAuthRequest(
            "CAM-B002", keyA, "", "10.0.0.1", "publish", "cameras/CAM-B002", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(req)).isEqualTo(MediaAuthDecision.UNAUTHORIZED);
  }

  @Test
  void userWithSurroundingWhitespaceIsForbidden403() {
    MediaAuthRequest req =
        new MediaAuthRequest(
            " CAM-A001 ", keyA, "", "10.0.0.1", "publish", "cameras/CAM-A001", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(req)).isEqualTo(MediaAuthDecision.FORBIDDEN);
    verifyNoInteractions(cameraRepository);
  }

  @Test
  void revokedCameraIsForbidden403() {
    cameraA.revoke(Instant.now());
    when(cameraRepository.findById("CAM-A001")).thenReturn(Optional.of(cameraA));
    MediaAuthRequest req =
        new MediaAuthRequest(
            "CAM-A001", keyA, "", "10.0.0.1", "publish", "cameras/CAM-A001", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(req)).isEqualTo(MediaAuthDecision.FORBIDDEN);
  }

  @Test
  void badPathOrUnsupportedProtocolIsForbidden403() {
    MediaAuthRequest badPath =
        new MediaAuthRequest(
            "CAM-A001", keyA, "", "10.0.0.1", "publish", "other/CAM-A001", "rtsp", "1", "");
    MediaAuthRequest nestedPath =
        new MediaAuthRequest(
            "CAM-A001", keyA, "", "10.0.0.1", "publish", "cameras/CAM-A001/sub", "rtsp", "1", "");
    MediaAuthRequest badProtocol =
        new MediaAuthRequest(
            "CAM-A001", keyA, "", "10.0.0.1", "publish", "cameras/CAM-A001", "webrtc", "1", "");
    MediaAuthRequest badAction =
        new MediaAuthRequest(
            "CAM-A001", keyA, "", "10.0.0.1", "api", "cameras/CAM-A001", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(badPath)).isEqualTo(MediaAuthDecision.FORBIDDEN);
    assertThat(authServiceReadEnabled.authenticate(nestedPath))
        .isEqualTo(MediaAuthDecision.FORBIDDEN);
    assertThat(authServiceReadEnabled.authenticate(badProtocol))
        .isEqualTo(MediaAuthDecision.FORBIDDEN);
    assertThat(authServiceReadEnabled.authenticate(badAction))
        .isEqualTo(MediaAuthDecision.FORBIDDEN);
    assertThat(authServiceReadEnabled.authenticate(null)).isEqualTo(MediaAuthDecision.FORBIDDEN);
  }

  @Test
  void readActionRespectsAllowPublishKeyReadToggle() {
    when(cameraRepository.findById("CAM-A001")).thenReturn(Optional.of(cameraA));
    MediaAuthRequest readReq =
        new MediaAuthRequest(
            "CAM-A001", keyA, "", "10.0.0.1", "read", "cameras/CAM-A001", "rtsp", "1", "");

    assertThat(authServiceReadEnabled.authenticate(readReq)).isEqualTo(MediaAuthDecision.OK);
    assertThat(authServiceReadDisabled.authenticate(readReq))
        .isEqualTo(MediaAuthDecision.FORBIDDEN);
  }

  @Test
  void passwordLongerThan72BytesReturns401WithoutThrowing() {
    when(cameraRepository.findById("CAM-A001")).thenReturn(Optional.of(cameraA));
    String oversizedPassword = "A".repeat(120);
    MediaAuthRequest req =
        new MediaAuthRequest(
            "CAM-A001",
            oversizedPassword,
            "",
            "10.0.0.1",
            "publish",
            "cameras/CAM-A001",
            "rtsp",
            "1",
            "");

    assertThat(authServiceReadEnabled.authenticate(req))
        .isEqualTo(MediaAuthDecision.UNAUTHORIZED);
  }

  @Test
  void mediaAuthRequestToStringRedactsSensitiveFields() {
    MediaAuthRequest req =
        new MediaAuthRequest(
            "CAM-A001",
            "raw-secret-password",
            "raw-secret-token",
            "10.0.0.1",
            "publish",
            "cameras/CAM-A001",
            "rtsp",
            "conn-1",
            "token=raw-query-secret");

    String rendered = req.toString();
    assertThat(rendered).contains("CAM-A001");
    assertThat(rendered).contains("[REDACTED]");
    assertThat(rendered).doesNotContain("raw-secret-password");
    assertThat(rendered).doesNotContain("raw-secret-token");
    assertThat(rendered).doesNotContain("raw-query-secret");
  }
}
