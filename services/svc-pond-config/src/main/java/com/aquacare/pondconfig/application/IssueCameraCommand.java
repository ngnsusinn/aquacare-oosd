package com.aquacare.pondconfig.application;

/**
 * Validated input command for Admin camera issuance ({@code POST /api/v1/cameras}).
 */
public record IssueCameraCommand(String cameraCode, String label) {}
