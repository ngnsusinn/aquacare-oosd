package com.aquacare.pondconfig.application;

import com.aquacare.pondconfig.domain.SensorChannel;
import com.aquacare.pondconfig.domain.SensorChannelConfig;
import com.aquacare.pondconfig.domain.SyncStatus;
import com.aquacare.pondconfig.domain.ThresholdRule;

/** Immutable result at the time of the original PATCH, including unchanged thresholds. */
public record SensorPatchResult(
    SensorChannel channel, boolean hidden, boolean enabled, SyncStatus status,
    double min, double max, int holdSeconds) {

  public static SensorPatchResult from(SensorChannelConfig sensor) {
    ThresholdRule rule = sensor.getThreshold();
    return new SensorPatchResult(
        sensor.getChannelCode(), sensor.isHidden(), sensor.isSamplingEnabled(),
        sensor.getSyncStatus(), rule.getMin(), rule.getMax(), rule.getHoldSeconds());
  }
}
