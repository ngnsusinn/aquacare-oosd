package com.aquacare.pondconfig.api;

import java.time.Instant;

/**
 * Short-lived camera playback session payload matching OpenAPI CameraSession (OOP-82).
 */
public record CameraSessionResponse(
    String token, Instant expiresAt, String webRtcUrl, String llHlsUrl) {}
