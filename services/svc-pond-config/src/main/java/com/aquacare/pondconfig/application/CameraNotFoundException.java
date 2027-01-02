package com.aquacare.pondconfig.application;

import org.springframework.http.HttpStatus;

/**
 * Thrown when the requested camera entry does not exist in the catalog (HTTP 404).
 */
public class CameraNotFoundException extends PondException {

  public CameraNotFoundException(String cameraCode) {
    super(
        HttpStatus.NOT_FOUND,
        "CAMERA_NOT_FOUND",
        "Không tìm thấy camera với mã: " + cameraCode + ".");
  }
}
