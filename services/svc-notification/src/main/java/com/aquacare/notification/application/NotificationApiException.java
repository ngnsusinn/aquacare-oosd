package com.aquacare.notification.application;

/** Domain error carrying an HTTP status and business error code for {@code svc-notification}. */
public class NotificationApiException extends RuntimeException {

  private final int httpStatus;
  private final String code;

  public NotificationApiException(int httpStatus, String code, String message) {
    super(message);
    this.httpStatus = httpStatus;
    this.code = code;
  }

  public int httpStatus() {
    return httpStatus;
  }

  public String code() {
    return code;
  }
}
