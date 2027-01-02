package com.aquacare.identity.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration properties for transactional outbox publishing in {@code svc-identity}. */
@ConfigurationProperties(prefix = "aquacare.outbox")
public record IdentityOutboxProperties(
    String exchange,
    long pollDelayMs,
    int batchSize,
    int maxRetries,
    long baseRetryDelaySeconds,
    long maxRetryDelaySeconds,
    long publishConfirmTimeoutMs,
    boolean relayEnabled) {

  public IdentityOutboxProperties {
    if (exchange == null || exchange.isBlank()) {
      exchange = "aquacare.events";
    }
    if (pollDelayMs <= 0L) {
      pollDelayMs = 500L;
    }
    if (batchSize <= 0) {
      batchSize = 50;
    }
    if (baseRetryDelaySeconds <= 0L) {
      baseRetryDelaySeconds = 2L;
    }
    if (maxRetryDelaySeconds < baseRetryDelaySeconds) {
      maxRetryDelaySeconds = Math.max(60L, baseRetryDelaySeconds);
    }
    if (publishConfirmTimeoutMs <= 0L) {
      publishConfirmTimeoutMs = 5000L;
    }
  }
}
