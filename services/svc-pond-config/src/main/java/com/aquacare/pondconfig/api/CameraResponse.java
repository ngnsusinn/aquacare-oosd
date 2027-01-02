package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.domain.CameraStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Admin camera catalog payload matching OpenAPI {@code Camera} schema. Never includes
 * {@code publishKey}, {@code publishKeyHash}, or internal RTSP URLs.
 */
public record CameraResponse(
    String cameraCode,
    String streamPath,
    CameraStatus status,
    String label,
    UUID boundPondId,
    Instant createdAt,
    Instant updatedAt,
    Instant keyRotatedAt,
    Instant revokedAt) {}
