package com.aquacare.pondconfig.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.aquacare.pondconfig.api.PondRequestParser;
import com.aquacare.pondconfig.domain.Camera;
import com.aquacare.pondconfig.domain.CameraRepository;
import com.aquacare.pondconfig.domain.Pond;
import com.aquacare.pondconfig.domain.PondProfileFactory;
import com.aquacare.pondconfig.domain.PondRepository;
import com.aquacare.pondconfig.domain.PondType;
import com.aquacare.pondconfig.infrastructure.ActuatorConfigRepository;
import com.aquacare.pondconfig.infrastructure.DashboardRepository;
import com.aquacare.pondconfig.infrastructure.MacProjection;
import com.aquacare.pondconfig.infrastructure.MacProjectionRepository;
import com.aquacare.pondconfig.infrastructure.OutboxPublisher;
import com.aquacare.pondconfig.infrastructure.RelayScheduleIdempotencyRepository;
import com.aquacare.pondconfig.infrastructure.SensorChannelConfigRepository;
import com.aquacare.pondconfig.infrastructure.SensorPatchRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
class PondServiceCameraBindingTest {

  private static final UUID OWNER_ID = UUID.randomUUID();
  private static final String MAC_1 = "AA:BB:CC:DD:EE:01";
  private static final String MAC_2 = "AA:BB:CC:DD:EE:02";
  private static final String BCRYPT_HASH =
      "$2a$04$7EqJtq98hPqEX7fNZaFWoOHi7lZ8r7i/0xI3d2oD2rF3mP9rN6u9K";

  @Mock private SensorPatchRepository patches;
  @Mock private RelayScheduleIdempotencyRepository relayScheduleIdempotency;
  @Mock private DashboardRepository dashboards;
  @Mock private PondRepository pondRepository;
  @Mock private CameraRepository cameraRepository;
  @Mock private SensorChannelConfigRepository sensorConfigRepository;
  @Mock private ActuatorConfigRepository actuatorConfigRepository;
  @Mock private MacProjectionRepository macProjectionRepository;
  @Mock private OutboxPublisher outboxPublisher;

  private ObjectMapper objectMapper;
  private PondRequestParser parser;
  private PondService pondService;

  @BeforeEach
  void setUp() {
    objectMapper = new ObjectMapper();
    parser = new PondRequestParser();
    pondService =
        new PondService(
            patches,
            relayScheduleIdempotency,
            dashboards,
            pondRepository,
            cameraRepository,
            sensorConfigRepository,
            actuatorConfigRepository,
            macProjectionRepository,
            new PondProfileFactory(),
            outboxPublisher,
            objectMapper);
  }

  @Test
  void parserAcceptsCameraCodeAndRejectsLegacyCameraStreamUrl() throws Exception {
    CreatePondCommand create =
        parser.parseCreate(
            objectMapper.readTree(
                """
                {
                  "pondName": "Ao 1",
                  "pondType": "COMMERCIAL",
                  "deviceMac": "AA:BB:CC:DD:EE:01",
                  "cameraCode": "CAM-A001"
                }
                """));
    assertThat(create.cameraCode()).isEqualTo("CAM-A001");

    assertThatThrownBy(
            () ->
                parser.parseCreate(
                    objectMapper.readTree(
                        """
                        {
                          "pondName": "Ao 1",
                          "pondType": "COMMERCIAL",
                          "deviceMac": "AA:BB:CC:DD:EE:01",
                          "cameraStreamUrl": "rtsp://192.168.1.50/stream1"
                        }
                        """)))
        .isInstanceOf(PondValidationException.class);

    assertThatThrownBy(
            () ->
                parser.parseUpdate(
                    objectMapper.readTree(
                        """
                        {
                          "cameraStreamUrl": "rtsp://192.168.1.50/stream1"
                        }
                        """)))
        .isInstanceOf(PondValidationException.class);

    UpdatePondCommand unbind =
        parser.parseUpdate(objectMapper.readTree("{\"cameraCode\": null}"));
    assertThat(unbind.updateCameraCode()).isTrue();
    assertThat(unbind.cameraCode()).isNull();
  }

  @Test
  void createPondWithValidActiveCameraSucceeds() {
    stubProvisionedMac(MAC_1);
    Camera camA = activeCamera("CAM-A001");
    when(pondRepository.existsByDeviceMac(MAC_1)).thenReturn(false);
    when(cameraRepository.findByCameraCodeForUpdate("CAM-A001")).thenReturn(Optional.of(camA));
    when(pondRepository.existsByCameraCode("CAM-A001")).thenReturn(false);
    when(pondRepository.saveAndFlush(any(Pond.class))).thenAnswer(inv -> inv.getArgument(0));

    PondDetails created =
        pondService.createPond(
            OWNER_ID, new CreatePondCommand("Ao 1", PondType.COMMERCIAL, MAC_1, "CAM-A001"));

    assertThat(created.pond().getCameraCode()).isEqualTo("CAM-A001");
    assertThat(created.pond().hasCameraBound()).isTrue();
  }

  @Test
  void createPondWithAlreadyBoundCameraThrows409() {
    stubProvisionedMac(MAC_1);
    when(pondRepository.existsByDeviceMac(MAC_1)).thenReturn(false);
    when(cameraRepository.findByCameraCodeForUpdate("CAM-A001"))
        .thenReturn(Optional.of(activeCamera("CAM-A001")));
    when(pondRepository.existsByCameraCode("CAM-A001")).thenReturn(true);

    assertThatThrownBy(
            () ->
                pondService.createPond(
                    OWNER_ID,
                    new CreatePondCommand("Ao 2", PondType.COMMERCIAL, MAC_1, "CAM-A001")))
        .isInstanceOf(CameraConflictException.class)
        .extracting(ex -> ((PondException) ex).getErrorCode())
        .isEqualTo("CAMERA_ALREADY_BOUND");
  }

  @Test
  void createPondWithUnregisteredOrRevokedCameraThrows422() {
    stubProvisionedMac(MAC_1);
    when(pondRepository.existsByDeviceMac(MAC_1)).thenReturn(false);
    when(cameraRepository.findByCameraCodeForUpdate("CAM-MISSING")).thenReturn(Optional.empty());

    assertThatThrownBy(
            () ->
                pondService.createPond(
                    OWNER_ID,
                    new CreatePondCommand("Ao 1", PondType.COMMERCIAL, MAC_1, "CAM-MISSING")))
        .isInstanceOf(InvalidCameraCodeException.class)
        .extracting(ex -> ((PondException) ex).getErrorCode())
        .isEqualTo("CAMERA_NOT_REGISTERED");

    Camera revoked = activeCamera("CAM-REV-1");
    revoked.revoke(Instant.now());
    when(cameraRepository.findByCameraCodeForUpdate("CAM-REV-1")).thenReturn(Optional.of(revoked));

    assertThatThrownBy(
            () ->
                pondService.createPond(
                    OWNER_ID,
                    new CreatePondCommand("Ao 1", PondType.COMMERCIAL, MAC_1, "CAM-REV-1")))
        .isInstanceOf(InvalidCameraCodeException.class)
        .extracting(ex -> ((PondException) ex).getErrorCode())
        .isEqualTo("CAMERA_NOT_ACTIVE");
  }

  @Test
  void updatePondEnforcesUniqueCameraAndSupportsIdempotentRebindAndUnbindForReuse() {
    UUID pond1Id = UUID.randomUUID();
    UUID pond2Id = UUID.randomUUID();
    Instant now = Instant.now();
    Pond pond1 = new Pond(pond1Id, OWNER_ID, "Ao 1", PondType.COMMERCIAL, MAC_1, "CAM-A001", now);
    Pond pond2 = new Pond(pond2Id, OWNER_ID, "Ao 2", PondType.COMMERCIAL, MAC_2, null, now);
    Camera camA = activeCamera("CAM-A001");
    Camera camB = activeCamera("CAM-B002");

    when(pondRepository.findById(pond1Id)).thenReturn(Optional.of(pond1));
    when(pondRepository.findById(pond2Id)).thenReturn(Optional.of(pond2));
    when(pondRepository.findByIdForUpdate(pond1Id)).thenReturn(Optional.of(pond1));
    when(pondRepository.findByIdForUpdate(pond2Id)).thenReturn(Optional.of(pond2));
    when(pondRepository.saveAndFlush(any(Pond.class))).thenAnswer(inv -> inv.getArgument(0));
    when(sensorConfigRepository.findByPondId(any())).thenReturn(List.of());
    when(dashboards.findById(any())).thenReturn(Optional.empty());

    // Idempotent rebind to same camera on pond1 succeeds without locking conflict.
    PondDetails sameRebind =
        pondService.updatePond(pond1Id, OWNER_ID, new UpdatePondCommand(null, null, true, "CAM-A001"));
    assertThat(sameRebind.pond().getCameraCode()).isEqualTo("CAM-A001");

    // Pond2 attempting to bind CAM-A001 while pond1 holds it -> 409 CAMERA_ALREADY_BOUND.
    when(cameraRepository.findByCameraCodeForUpdate("CAM-A001")).thenReturn(Optional.of(camA));
    when(pondRepository.existsByCameraCodeAndIdNot("CAM-A001", pond2Id)).thenReturn(true);
    assertThatThrownBy(
            () ->
                pondService.updatePond(
                    pond2Id, OWNER_ID, new UpdatePondCommand(null, null, true, "CAM-A001")))
        .isInstanceOf(CameraConflictException.class)
        .extracting(ex -> ((PondException) ex).getErrorCode())
        .isEqualTo("CAMERA_ALREADY_BOUND");

    // Pond2 binds distinct CAM-B002 cleanly -> two ponds with two distinct cameras.
    when(cameraRepository.findByCameraCodeForUpdate("CAM-B002")).thenReturn(Optional.of(camB));
    when(pondRepository.existsByCameraCodeAndIdNot("CAM-B002", pond2Id)).thenReturn(false);
    PondDetails pond2WithCamB =
        pondService.updatePond(pond2Id, OWNER_ID, new UpdatePondCommand(null, null, true, "CAM-B002"));
    assertThat(pond2WithCamB.pond().getCameraCode()).isEqualTo("CAM-B002");

    // Unbind CAM-A001 from pond1 via null -> frees CAM-A001 for pond2.
    PondDetails unboundPond1 =
        pondService.updatePond(pond1Id, OWNER_ID, new UpdatePondCommand(null, null, true, null));
    assertThat(unboundPond1.pond().getCameraCode()).isNull();

    when(pondRepository.existsByCameraCodeAndIdNot("CAM-A001", pond2Id)).thenReturn(false);
    PondDetails pond2ReboundToCamA =
        pondService.updatePond(pond2Id, OWNER_ID, new UpdatePondCommand(null, null, true, "CAM-A001"));
    assertThat(pond2ReboundToCamA.pond().getCameraCode()).isEqualTo("CAM-A001");
  }

  @Test
  void databaseConstraintTranslatorMapsCameraConstraints() {
    DataIntegrityViolationException uniquePondCam =
        new DataIntegrityViolationException(
            "dup",
            new ConstraintViolationException("dup", new SQLException("dup", "23505"), "uq_ponds_camera_code"));
    DataIntegrityViolationException fkPondCam =
        new DataIntegrityViolationException(
            "fk",
            new ConstraintViolationException("fk", new SQLException("fk", "23503"), "fk_ponds_camera_code"));
    DataIntegrityViolationException chkPondCam =
        new DataIntegrityViolationException(
            "chk",
            new ConstraintViolationException(
                "chk", new SQLException("chk", "23514"), "chk_ponds_camera_code_format"));
    DataIntegrityViolationException pkCam =
        new DataIntegrityViolationException(
            "pk",
            new ConstraintViolationException("pk", new SQLException("pk", "23505"), "cameras_pkey"));

    assertThat(DatabaseConstraintTranslator.translate(uniquePondCam))
        .get()
        .extracting(PondException::getErrorCode)
        .isEqualTo("CAMERA_ALREADY_BOUND");
    assertThat(DatabaseConstraintTranslator.translate(fkPondCam))
        .get()
        .extracting(PondException::getErrorCode)
        .isEqualTo("CAMERA_NOT_REGISTERED");
    assertThat(DatabaseConstraintTranslator.translate(chkPondCam))
        .get()
        .extracting(PondException::getErrorCode)
        .isEqualTo("INVALID_CAMERA_CODE");
    assertThat(DatabaseConstraintTranslator.translate(pkCam))
        .get()
        .extracting(PondException::getErrorCode)
        .isEqualTo("CAMERA_CODE_EXISTS");
  }

  private void stubProvisionedMac(String mac) {
    MacProjection projection = org.mockito.Mockito.mock(MacProjection.class);
    when(projection.isOwnedOrUnassigned(OWNER_ID)).thenReturn(true);
    when(projection.isBindable()).thenReturn(true);
    when(macProjectionRepository.findById(mac)).thenReturn(Optional.of(projection));
  }

  private Camera activeCamera(String code) {
    return new Camera(code, BCRYPT_HASH, "Cam " + code, UUID.randomUUID(), Instant.now());
  }
}
