package com.aquacare.pondconfig.application;

import org.springframework.http.HttpStatus;

/**
 * Thrown when a camera code fails format validation, is not registered in the camera catalog, or
 * is no longer active (HTTP 422).
 */
public class InvalidCameraCodeException extends PondException {

  private InvalidCameraCodeException(String code, String message) {
    super(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
  }

  public static InvalidCameraCodeException invalidFormat() {
    return new InvalidCameraCodeException(
        "INVALID_CAMERA_CODE",
        "Mã camera phải từ 3 đến 64 ký tự chữ hoa, số, '_' hoặc '-' (ví dụ CAM-A1B2C3D4).");
  }

  public static InvalidCameraCodeException notRegistered() {
    return new InvalidCameraCodeException(
        "CAMERA_NOT_REGISTERED", "Mã camera không tồn tại trong danh mục camera đã cấp.");
  }

  public static InvalidCameraCodeException notActive() {
    return new InvalidCameraCodeException(
        "CAMERA_NOT_ACTIVE", "Camera này đã bị thu hồi và không thể gắn vào ao.");
  }
}
