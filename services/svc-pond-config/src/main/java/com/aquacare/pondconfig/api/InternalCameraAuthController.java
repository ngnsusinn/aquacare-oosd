package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.application.CameraPublishAuthService;
import com.aquacare.pondconfig.application.MediaAuthDecision;
import com.aquacare.pondconfig.application.MediaAuthRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal-only webhook endpoint called by MediaMTX on the Docker internal network to verify
 * per-camera publish (and optionally admin read) credentials (OOP-54).
 */
@RestController
@RequestMapping(path = "/internal/camera")
public class InternalCameraAuthController {

  private final CameraPublishAuthService authService;

  public InternalCameraAuthController(CameraPublishAuthService authService) {
    this.authService = authService;
  }

  @PostMapping(path = "/auth", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> authenticate(@RequestBody(required = false) MediaAuthRequest request) {
    MediaAuthDecision decision = authService.authenticate(request);
    return ResponseEntity.status(decision.httpStatus()).build();
  }
}
