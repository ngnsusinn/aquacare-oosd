package com.aquacare.iotdevice.application;

import org.springframework.http.HttpStatus;

/** Raised when no runtime state exists for the requested device MAC. */
public class DeviceNotFoundException extends DeviceException {

  public DeviceNotFoundException(String mac) {
    super(
        HttpStatus.NOT_FOUND,
        "DEVICE_NOT_FOUND",
        "Không tìm thấy trạng thái kết nối của thiết bị " + mac + ".");
  }
}
