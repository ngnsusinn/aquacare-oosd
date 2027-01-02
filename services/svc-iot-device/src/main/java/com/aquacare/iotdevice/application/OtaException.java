package com.aquacare.iotdevice.application;

import org.springframework.http.HttpStatus;

/** Ngoại lệ nghiệp vụ có mã lỗi OpenAPI cho các API phát hành firmware và OTA (OOP-57). */
public class OtaException extends RuntimeException {

  private final HttpStatus status;
  private final String errorCode;

  public OtaException(HttpStatus status, String errorCode, String message) {
    super(message);
    this.status = status;
    this.errorCode = errorCode;
  }

  public HttpStatus getStatus() {
    return status;
  }

  public String getErrorCode() {
    return errorCode;
  }
}
