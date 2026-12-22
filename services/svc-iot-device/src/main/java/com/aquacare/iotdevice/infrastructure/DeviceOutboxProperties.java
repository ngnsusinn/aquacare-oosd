package com.aquacare.iotdevice.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration properties for transactional outbox publishing to RabbitMQ. */
@ConfigurationProperties(prefix = "aquacare.outbox")
public record DeviceOutboxProperties(
    String exchange,
    long pollDelayMs,
    int batchSize,
    int maxRetries,
    long baseRetryDelaySeconds,
    long maxRetryDelaySeconds,
    boolean relayEnabled) {

  public DeviceOutboxProperties {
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
  }
}
