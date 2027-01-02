package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.application.CameraSummary;
import com.aquacare.pondconfig.application.IssuedCameraResult;
import org.springframework.stereotype.Component;

/**
 * Maps internal camera catalog summaries and one-time issuance results to OpenAPI DTOs.
 */
@Component
public class CameraMapper {

  public CameraResponse toResponse(CameraSummary summary) {
    return new CameraResponse(
        summary.cameraCode(),
        summary.streamPath(),
        summary.status(),
        summary.label(),
        summary.boundPondId(),
        summary.createdAt(),
        summary.updatedAt(),
        summary.keyRotatedAt(),
        summary.revokedAt());
  }

  public CameraIssuedResponse toIssuedResponse(IssuedCameraResult result) {
    CameraSummary summary = result.camera();
    return new CameraIssuedResponse(
        summary.cameraCode(),
        summary.streamPath(),
        summary.status(),
        summary.label(),
        summary.boundPondId(),
        summary.createdAt(),
        summary.updatedAt(),
        summary.keyRotatedAt(),
        summary.revokedAt(),
        result.publishKey());
  }
}
