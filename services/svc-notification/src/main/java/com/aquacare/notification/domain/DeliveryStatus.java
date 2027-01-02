package com.aquacare.notification.domain;

/** Lifecycle status for each per-channel notification delivery row. */
public enum DeliveryStatus {
  PENDING,
  SENT,
  RETRYING,
  DLQ_FAILED,
  SKIPPED
}
