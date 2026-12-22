package com.aquacare.iotdevice.application;

import org.springframework.http.HttpStatus;

/** Raised when HTTP request parameters fail format or domain validation (HTTP 422). */
public class DeviceValidationException extends DeviceException {

  public DeviceValidationException(String message) {
    super(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", message);
  }

  public DeviceValidationException(String code, String message) {
    super(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
  }
}
