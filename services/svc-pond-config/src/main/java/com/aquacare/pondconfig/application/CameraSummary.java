package com.aquacare.pondconfig.application;

import com.aquacare.pondconfig.domain.CameraStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Read projection of a camera catalog entry enriched with its currently bound pond ID (if any).
 * Never contains {@code publishKey} or {@code publishKeyHash}.
 */
public record CameraSummary(
    String cameraCode,
    String streamPath,
    CameraStatus status,
    String label,
    UUID boundPondId,
    Instant createdAt,
    Instant updatedAt,
    Instant keyRotatedAt,
    Instant revokedAt) {}
