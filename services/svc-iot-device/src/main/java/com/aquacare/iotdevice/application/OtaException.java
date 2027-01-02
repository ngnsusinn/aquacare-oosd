package com.aquacare.iotdevice.application;

import java.util.Map;
import org.springframework.http.HttpStatus;

/** Ngoại lệ nghiệp vụ có mã lỗi OpenAPI cho các API phát hành firmware và OTA (OOP-57). */
public class OtaException extends RuntimeException {

  private final HttpStatus status;
  private final String errorCode;
  private final Map<String, String> headers;

  public OtaException(HttpStatus status, String errorCode, String message) {
    this(status, errorCode, message, Map.of());
  }

  public OtaException(
      HttpStatus status, String errorCode, String message, Map<String, String> headers) {
    super(message);
    this.status = status;
    this.errorCode = errorCode;
    this.headers = headers == null ? Map.of() : Map.copyOf(headers);
  }

  public HttpStatus getStatus() {
    return status;
  }

  public String getErrorCode() {
    return errorCode;
  }

  public Map<String, String> getHeaders() {
    return headers;
  }
}
