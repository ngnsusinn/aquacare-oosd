package com.aquacare.identity.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Brute-force protection thresholds for repeated failed password attempts.
 */
@ConfigurationProperties(prefix = "aquacare.security.lockout")
public record LockoutProperties(int maxFailedAttempts, long lockoutSeconds) {}
