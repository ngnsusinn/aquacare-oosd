package com.aquacare.iotdevice.application;

import org.springframework.http.HttpStatus;

/** Base application exception mapped to OpenAPI Error responses. */
public abstract class DeviceException extends RuntimeException {

  private final HttpStatus status;
  private final String code;

  protected DeviceException(HttpStatus status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code;
  }

  public HttpStatus getStatus() {
    return status;
  }

  public String getCode() {
    return code;
  }
}
