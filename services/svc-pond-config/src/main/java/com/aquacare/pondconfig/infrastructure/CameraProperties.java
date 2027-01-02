package com.aquacare.pondconfig.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for camera publish authentication via MediaMTX (OOP-54).
 */
@ConfigurationProperties(prefix = "aquacare.camera")
public record CameraProperties(boolean allowPublishKeyRead) {}
