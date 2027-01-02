package com.aquacare.notification.domain;

/** Result returned by a {@link NotificationSender} strategy implementation. */
public record DeliveryResult(Outcome outcome, String errorCode, String safeErrorMessage) {

  public enum Outcome {
    SENT,
    SKIPPED,
    FAILED
  }

  public static DeliveryResult sent() {
    return new DeliveryResult(Outcome.SENT, null, null);
  }

  public static DeliveryResult skipped(String code, String safeMessage) {
    return new DeliveryResult(Outcome.SKIPPED, code, safeMessage);
  }

  public static DeliveryResult failed(String code, String safeMessage) {
    return new DeliveryResult(Outcome.FAILED, code, safeMessage);
  }
}
