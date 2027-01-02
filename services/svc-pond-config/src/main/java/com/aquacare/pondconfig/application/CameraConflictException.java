package com.aquacare.pondconfig.application;

import org.springframework.http.HttpStatus;

/**
 * Thrown when a camera catalog operation or 1-1 pond/camera binding conflicts with current state
 * (HTTP 409).
 */
public class CameraConflictException extends PondException {

  private CameraConflictException(String code, String message) {
    super(HttpStatus.CONFLICT, code, message);
  }

  public static CameraConflictException cameraAlreadyBound() {
    return new CameraConflictException(
        "CAMERA_ALREADY_BOUND", "Mã camera đang được gắn với một ao khác.");
  }

  public static CameraConflictException cameraCodeAlreadyExists() {
    return new CameraConflictException(
        "CAMERA_CODE_EXISTS", "Mã camera đã tồn tại trong danh mục.");
  }

  public static CameraConflictException cameraRevoked() {
    return new CameraConflictException(
        "CAMERA_REVOKED", "Camera đã bị thu hồi, không thể xoay vòng khóa đẩy luồng.");
  }
}
