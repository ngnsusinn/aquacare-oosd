package com.aquacare.notification.domain;

/** Monitored water-quality sensor channels matching {@code SensorChannel} in contracts. */
public enum SensorChannel {
  PH("pH", ""),
  TDS("TDS", "ppm"),
  TEMP("Nhiệt độ", "°C"),
  LEVEL("Mực nước", "%");

  private final String displayName;
  private final String unit;

  SensorChannel(String displayName, String unit) {
    this.displayName = displayName;
    this.unit = unit;
  }

  public String displayName() {
    return displayName;
  }

  public String unit() {
    return unit;
  }
}
