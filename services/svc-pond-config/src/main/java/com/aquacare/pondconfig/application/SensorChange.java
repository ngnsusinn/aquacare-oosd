package com.aquacare.pondconfig.application;

import com.aquacare.pondconfig.domain.SensorChannel;

/** Null flags mean unchanged. */
public record SensorChange(
    SensorChannel channel, Boolean hidden, Boolean enabled, boolean confirmed) {

  public boolean affectsSafety() {
    return channel == SensorChannel.PH || channel == SensorChannel.TEMP;
  }
}
