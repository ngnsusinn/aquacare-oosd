package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.application.CameraService;
import com.aquacare.pondconfig.application.IssueCameraCommand;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Admin-only REST controller for managing the farm camera catalog and issuing/rotating one-time
 * per-camera MediaMTX publish keys (OOP-54, FR-FEED-005, NFR-SEC-003).
 */
@RestController
@RequestMapping(path = "/api/v1/cameras", produces = MediaType.APPLICATION_JSON_VALUE)
public class CameraAdminController {

  private static final String CACHE_CONTROL_NO_STORE = "no-store";
  private static final String PRAGMA_NO_CACHE = "no-cache";

  private final CameraService cameraService;
  private final CameraRequestParser requestParser;
  private final CameraMapper cameraMapper;
  private final AuthenticatedUserResolver userResolver;

  public CameraAdminController(
      CameraService cameraService,
      CameraRequestParser requestParser,
      CameraMapper cameraMapper,
      AuthenticatedUserResolver userResolver) {
    this.cameraService = cameraService;
    this.requestParser = requestParser;
    this.cameraMapper = cameraMapper;
    this.userResolver = userResolver;
  }

  @GetMapping
  public List<CameraResponse> listCameras() {
    return cameraService.listCameras().stream().map(cameraMapper::toResponse).toList();
  }

  @PostMapping
  public ResponseEntity<CameraIssuedResponse> issueCamera(
      @AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) JsonNode body) {
    UUID adminUserId = userResolver.requireUserId(jwt);
    IssueCameraCommand command = requestParser.parseIssue(body);
    CameraIssuedResponse response =
        cameraMapper.toIssuedResponse(cameraService.issueCamera(adminUserId, command));
    URI location =
        ServletUriComponentsBuilder.fromCurrentRequest()
            .path("/{cameraCode}")
            .buildAndExpand(response.cameraCode())
            .toUri();
    return ResponseEntity.created(location)
        .header(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL_NO_STORE)
        .header(HttpHeaders.PRAGMA, PRAGMA_NO_CACHE)
        .body(response);
  }

  @GetMapping("/{cameraCode}")
  public CameraResponse getCamera(@PathVariable("cameraCode") String cameraCode) {
    return cameraMapper.toResponse(cameraService.getCamera(cameraCode));
  }

  @PostMapping("/{cameraCode}/rotate-key")
  public ResponseEntity<CameraIssuedResponse> rotatePublishKey(
      @AuthenticationPrincipal Jwt jwt, @PathVariable("cameraCode") String cameraCode) {
    UUID adminUserId = userResolver.requireUserId(jwt);
    CameraIssuedResponse response =
        cameraMapper.toIssuedResponse(cameraService.rotatePublishKey(adminUserId, cameraCode));
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL_NO_STORE)
        .header(HttpHeaders.PRAGMA, PRAGMA_NO_CACHE)
        .body(response);
  }

  @PostMapping("/{cameraCode}/revoke")
  public CameraResponse revokeCamera(
      @AuthenticationPrincipal Jwt jwt, @PathVariable("cameraCode") String cameraCode) {
    UUID adminUserId = userResolver.requireUserId(jwt);
    return cameraMapper.toResponse(cameraService.revokeCamera(adminUserId, cameraCode));
  }
}
