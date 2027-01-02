package com.aquacare.pondconfig.application;

import org.springframework.http.HttpStatus;

/**
 * Thrown when camera token signing is not configured and fails closed (HTTP 503).
 */
public class CameraServiceUnavailableException extends PondException {

  public CameraServiceUnavailableException() {
    super(
        HttpStatus.SERVICE_UNAVAILABLE,
        "CAMERA_AUTH_NOT_CONFIGURED",
        "Dịch vụ xác thực camera chưa sẵn sàng.");
  }
}
