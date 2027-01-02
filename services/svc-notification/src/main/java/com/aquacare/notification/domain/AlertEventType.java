package com.aquacare.notification.domain;

/** Domain event names mapped to alerts in {@code notification_schema.alerts}. */
public enum AlertEventType {
  ThresholdBreached,
  ThresholdRecovered,
  DeviceOffline,
  WaterTrendWarning
}
