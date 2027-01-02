package com.aquacare.iotdevice.application;

import org.springframework.http.HttpStatus;

/**
 * Ngoại lệ nghiệp vụ có mã lỗi OpenAPI cho API quản lý tài khoản MQTT động của thiết bị (OOP-52).
 * Thông điệp tuyệt đối không được chứa mật khẩu hay bí mật.
 */
public class DeviceCredentialException extends RuntimeException {

  private final HttpStatus status;
  private final String errorCode;

  public DeviceCredentialException(HttpStatus status, String errorCode, String message) {
    super(message);
    this.status = status;
    this.errorCode = errorCode;
  }

  public DeviceCredentialException(
      HttpStatus status, String errorCode, String message, Throwable cause) {
    super(message, cause);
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
