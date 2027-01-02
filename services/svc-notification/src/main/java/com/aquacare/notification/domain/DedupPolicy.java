package com.aquacare.notification.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Deduplication cooldown policy suppressing repeated notifications for the same active incident
 * within the configured window (default 30 minutes per FR-MON-002 / OOP-84).
 */
public final class DedupPolicy {

  private final Duration cooldown;

  public DedupPolicy(Duration cooldown) {
    if (cooldown == null || cooldown.isNegative()) {
      throw new IllegalArgumentException("cooldown must not be null or negative");
    }
    this.cooldown = cooldown;
  }

  public boolean shouldSuppress(boolean incidentActive, Instant lastNotifiedAt, Instant now) {
    if (!incidentActive || lastNotifiedAt == null || cooldown.isZero()) {
      return false;
    }
    return now.isBefore(lastNotifiedAt.plus(cooldown));
  }

  public static String thresholdIncidentKey(UUID pondId, SensorChannel channel) {
    return "THRESHOLD:" + pondId + ":" + channel.name();
  }

  public static String offlineIncidentKey(String deviceMac) {
    return "OFFLINE:" + deviceMac;
  }
}
