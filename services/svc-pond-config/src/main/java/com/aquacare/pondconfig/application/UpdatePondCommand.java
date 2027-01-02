package com.aquacare.pondconfig.application;

import com.aquacare.pondconfig.domain.PondType;

/**
 * Validated partial update command for PATCH /ponds/{pondId}. Preserves MAC binding untouched and
 * supports binding or unbinding a camera via {@code cameraCode}.
 */
public record UpdatePondCommand(
    String pondName,
    PondType pondType,
    boolean updateCameraCode,
    String cameraCode) {}
