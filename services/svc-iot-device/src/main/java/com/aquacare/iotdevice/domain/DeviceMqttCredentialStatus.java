package com.aquacare.iotdevice.domain;

/**
 * Trạng thái vòng đời của tài khoản MQTT động theo từng MAC thiết bị (OOP-52).
 */
public enum DeviceMqttCredentialStatus {
  ACTIVE,
  REVOKED
}
