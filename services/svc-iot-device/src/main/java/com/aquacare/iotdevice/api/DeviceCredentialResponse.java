package com.aquacare.iotdevice.api;

import com.aquacare.iotdevice.domain.DeviceMqttCredential;
import com.aquacare.iotdevice.domain.DeviceMqttCredentialStatus;
import java.time.Instant;

/**
 * Phản hồi siêu dữ liệu tài khoản MQTT của thiết bị (tuyệt đối không bao giờ chứa mật khẩu,
 * OOP-52).
 */
public record DeviceCredentialResponse(
    String deviceMac,
    String username,
    String roleName,
    DeviceMqttCredentialStatus status,
    int rotationCount,
    Instant issuedAt,
    Instant reissuedAt,
    Instant firstConnectedAt,
    Instant revokedAt) {

  public static DeviceCredentialResponse from(DeviceMqttCredential credential) {
    return new DeviceCredentialResponse(
        credential.colonMac(),
        credential.mqttUsername(),
        credential.roleName(),
        credential.status(),
        credential.rotationCount(),
        credential.issuedAt(),
        credential.reissuedAt(),
        credential.firstConnectedAt(),
        credential.revokedAt());
  }
}
