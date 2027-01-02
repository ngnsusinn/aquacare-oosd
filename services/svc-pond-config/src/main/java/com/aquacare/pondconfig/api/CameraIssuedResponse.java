package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.domain.CameraStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * One-time Admin camera response matching OpenAPI {@code CameraIssued} schema. Returned ONLY on
 * camera issuance or publish key rotation with {@code Cache-Control: no-store}.
 */
public record CameraIssuedResponse(
    String cameraCode,
    String streamPath,
    CameraStatus status,
    String label,
    UUID boundPondId,
    Instant createdAt,
    Instant updatedAt,
    Instant keyRotatedAt,
    Instant revokedAt,
    String publishKey) {

  @Override
  public String toString() {
    return "CameraIssuedResponse{cameraCode='" + cameraCode
        + "', status=" + status + ", publishKey=[REDACTED]}";
  }
}
