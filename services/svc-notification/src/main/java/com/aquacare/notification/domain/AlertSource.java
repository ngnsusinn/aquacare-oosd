package com.aquacare.notification.domain;

/** Origin category of an alert stored in {@code notification_schema.alerts}. */
public enum AlertSource {
  THRESHOLD,
  ML_FORECAST,
  OFFLINE
}
