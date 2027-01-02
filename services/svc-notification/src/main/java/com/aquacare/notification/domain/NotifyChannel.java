package com.aquacare.notification.domain;

/** Supported alert delivery channels matching {@code NotifyChannel} in OpenAPI/AsyncAPI. */
public enum NotifyChannel {
  WEB_PUSH,
  EMAIL,
  MESSAGING
}
