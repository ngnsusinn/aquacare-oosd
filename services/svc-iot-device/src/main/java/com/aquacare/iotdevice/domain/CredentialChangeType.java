package com.aquacare.iotdevice.domain;

/**
 * Loại biến động tài khoản MQTT thiết bị phát qua sự kiện {@code DeviceCredentialChanged} (OOP-52).
 */
public enum CredentialChangeType {
  ISSUED,
  REISSUED,
  FIRST_CONNECTED,
  REVOKED
}
