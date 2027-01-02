package com.aquacare.pondconfig.application;

import java.time.Instant;

/**
 * Application DTO representing a short-lived signed camera playback session (OOP-82).
 */
public record CameraSession(
    String token, Instant expiresAt, String webRtcUrl, String llHlsUrl) {}
