package com.aquacare.pondconfig.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.aquacare.pondconfig.application.CameraPublishAuthService;
import com.aquacare.pondconfig.application.CameraService;
import com.aquacare.pondconfig.application.CameraSummary;
import com.aquacare.pondconfig.application.IssueCameraCommand;
import com.aquacare.pondconfig.application.IssuedCameraResult;
import com.aquacare.pondconfig.application.MediaAuthDecision;
import com.aquacare.pondconfig.application.MediaAuthRequest;
import com.aquacare.pondconfig.application.PondDetails;
import com.aquacare.pondconfig.application.PondService;
import com.aquacare.pondconfig.domain.CameraStatus;
import com.aquacare.pondconfig.domain.Pond;
import com.aquacare.pondconfig.domain.PondType;
import com.aquacare.pondconfig.infrastructure.SecurityConfig;
import com.aquacare.pondconfig.infrastructure.SecurityErrorWriter;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(
    controllers = {
      CameraAdminController.class,
      InternalCameraAuthController.class,
      PondController.class
    })
@Import({
  SecurityConfig.class,
  SecurityErrorWriter.class,
  PondExceptionHandler.class,
  AuthenticatedUserResolver.class,
  CameraRequestParser.class,
  CameraMapper.class,
  PondRequestParser.class,
  PondMapper.class
})
class CameraWebSecurityTest {

  private static final UUID ADMIN_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID CUSTOMER_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final String ADMIN_TOKEN = "admin-jwt-token";
  private static final String CUSTOMER_TOKEN = "customer-jwt-token";

  @Autowired private MockMvc mockMvc;

  @MockitoBean private CameraService cameraService;
  @MockitoBean private CameraPublishAuthService cameraPublishAuthService;
  @MockitoBean private PondService pondService;
  @MockitoBean private JwtDecoder jwtDecoder;

  @BeforeEach
  void setUpJwtDecoder() {
    Instant now = Instant.now();
    Jwt adminJwt =
        Jwt.withTokenValue(ADMIN_TOKEN)
            .header("alg", "RS256")
            .subject(ADMIN_ID.toString())
            .claim("role", "ADMIN")
            .claim("type", "access")
            .issuedAt(now)
            .expiresAt(now.plusSeconds(300))
            .build();
    Jwt customerJwt =
        Jwt.withTokenValue(CUSTOMER_TOKEN)
            .header("alg", "RS256")
            .subject(CUSTOMER_ID.toString())
            .claim("role", "CUSTOMER")
            .claim("type", "access")
            .issuedAt(now)
            .expiresAt(now.plusSeconds(300))
            .build();

    when(jwtDecoder.decode(ADMIN_TOKEN)).thenReturn(adminJwt);
    when(jwtDecoder.decode(CUSTOMER_TOKEN)).thenReturn(customerJwt);
  }

  @Test
  void adminCanIssueCameraAndReceivesNoStoreHeadersAndOneTimeKey() throws Exception {
    Instant now = Instant.now();
    CameraSummary summary =
        new CameraSummary(
            "CAM-A001", "cameras/CAM-A001", CameraStatus.ACTIVE, "Tapo 1", null, now, now, now, null);
    when(cameraService.issueCamera(eq(ADMIN_ID), any(IssueCameraCommand.class)))
        .thenReturn(new IssuedCameraResult(summary, "one-time-publish-key-43-chars-placeholder12"));

    mockMvc
        .perform(
            post("/api/v1/cameras")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"cameraCode\":\"CAM-A001\",\"label\":\"Tapo 1\"}"))
        .andExpect(status().isCreated())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
        .andExpect(header().string(HttpHeaders.LOCATION, containsString("/api/v1/cameras/CAM-A001")))
        .andExpect(jsonPath("$.cameraCode").value("CAM-A001"))
        .andExpect(jsonPath("$.streamPath").value("cameras/CAM-A001"))
        .andExpect(jsonPath("$.publishKey").value("one-time-publish-key-43-chars-placeholder12"));
  }

  @Test
  void adminCanIssueCameraWithEmptyBodyAndRotateAndRevoke() throws Exception {
    Instant now = Instant.now();
    CameraSummary active =
        new CameraSummary(
            "CAM-AUTO0001",
            "cameras/CAM-AUTO0001",
            CameraStatus.ACTIVE,
            null,
            null,
            now,
            now,
            now,
            null);
    CameraSummary revoked =
        new CameraSummary(
            "CAM-AUTO0001",
            "cameras/CAM-AUTO0001",
            CameraStatus.REVOKED,
            null,
            null,
            now,
            now,
            now,
            now);

    when(cameraService.issueCamera(eq(ADMIN_ID), any(IssueCameraCommand.class)))
        .thenReturn(new IssuedCameraResult(active, "generated-publish-key-43-chars-placeholder1"));
    when(cameraService.rotatePublishKey(ADMIN_ID, "CAM-AUTO0001"))
        .thenReturn(new IssuedCameraResult(active, "rotated-publish-key-43-chars-placeholder123"));
    when(cameraService.revokeCamera(ADMIN_ID, "CAM-AUTO0001")).thenReturn(revoked);

    mockMvc
        .perform(
            post("/api/v1/cameras").header(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN))
        .andExpect(status().isCreated())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.cameraCode").value("CAM-AUTO0001"));

    mockMvc
        .perform(
            post("/api/v1/cameras/CAM-AUTO0001/rotate-key")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
        .andExpect(jsonPath("$.publishKey").value("rotated-publish-key-43-chars-placeholder123"));

    mockMvc
        .perform(
            post("/api/v1/cameras/CAM-AUTO0001/revoke")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("REVOKED"))
        .andExpect(content().string(not(containsString("publishKey"))));
  }

  @Test
  void customerAndUnauthenticatedUsersAreBlockedFromAdminCameraEndpoints() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/cameras")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + CUSTOMER_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isForbidden());

    mockMvc
        .perform(
            get("/api/v1/cameras")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + CUSTOMER_TOKEN))
        .andExpect(status().isForbidden());

    mockMvc
        .perform(post("/api/v1/cameras").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void internalCameraAuthEndpointWorksWithoutJwtAndReturnsDecisionStatuses() throws Exception {
    when(cameraPublishAuthService.authenticate(any(MediaAuthRequest.class)))
        .thenReturn(
            MediaAuthDecision.OK,
            MediaAuthDecision.UNAUTHORIZED,
            MediaAuthDecision.FORBIDDEN);

    String payload =
        """
        {
          "user": "CAM-A001",
          "password": "secret",
          "action": "publish",
          "path": "cameras/CAM-A001",
          "protocol": "rtsp"
        }
        """;

    mockMvc
        .perform(
            post("/internal/camera/auth")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload))
        .andExpect(status().isOk());

    mockMvc
        .perform(
            post("/internal/camera/auth")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload))
        .andExpect(status().isUnauthorized());

    mockMvc
        .perform(
            post("/internal/camera/auth")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload))
        .andExpect(status().isForbidden());
  }

  @Test
  void customerPondEndpointsExposeCameraCodeAndRejectCameraStreamUrl() throws Exception {
    Instant now = Instant.now();
    Pond pond =
        new Pond(
            UUID.randomUUID(),
            CUSTOMER_ID,
            "Ao Koi 1",
            PondType.ORNAMENTAL,
            "AA:BB:CC:DD:EE:01",
            "CAM-A001",
            now);
    when(pondService.listPonds(CUSTOMER_ID))
        .thenReturn(List.of(new PondDetails(pond, List.of(), List.of())));

    mockMvc
        .perform(
            get("/api/v1/ponds").header(HttpHeaders.AUTHORIZATION, "Bearer " + CUSTOMER_TOKEN))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].cameraCode").value("CAM-A001"))
        .andExpect(content().string(not(containsString("cameraStreamUrl"))))
        .andExpect(content().string(not(containsString("publishKey"))));

    mockMvc
        .perform(
            post("/api/v1/ponds")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + CUSTOMER_TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {
                      "pondName": "Ao 2",
                      "pondType": "COMMERCIAL",
                      "deviceMac": "AA:BB:CC:DD:EE:02",
                      "cameraStreamUrl": "rtsp://192.168.1.20/stream1"
                    }
                    """))
        .andExpect(status().isUnprocessableEntity());
  }
}
