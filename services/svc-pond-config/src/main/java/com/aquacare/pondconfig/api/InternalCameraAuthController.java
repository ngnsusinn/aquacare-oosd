package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.application.CameraTokenService;
import com.aquacare.pondconfig.application.MediaAuthDecision;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal webhook controller invoked by MediaMTX to authorize camera read and publish requests
 * (OOP-82, SRS FR-FEED-005).
 */
@RestController
@RequestMapping("/internal/camera")
public class InternalCameraAuthController {

  private final CameraTokenService cameraTokenService;

  public InternalCameraAuthController(CameraTokenService cameraTokenService) {
    this.cameraTokenService = cameraTokenService;
  }

  @PostMapping(path = "/auth", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> authorize(@RequestBody MediaAuthRequest request) {
    MediaAuthDecision decision = cameraTokenService.authorizeMediaRequest(request);
    return ResponseEntity.status(decision.httpStatus()).build();
  }
}
