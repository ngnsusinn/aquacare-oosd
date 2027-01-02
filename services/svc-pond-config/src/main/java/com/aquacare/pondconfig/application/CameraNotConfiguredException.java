package com.aquacare.pondconfig.application;

import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * Thrown when a pond does not have a monitoring camera stream configured (HTTP 404).
 */
public class CameraNotConfiguredException extends PondException {

  public CameraNotConfiguredException(UUID pondId) {
    super(
        HttpStatus.NOT_FOUND,
        "CAMERA_NOT_CONFIGURED",
        "Ao chưa được cấu hình camera giám sát.");
  }
}
