package com.aquacare.iotdevice.api;

import com.aquacare.iotdevice.application.DeviceCredentialService;
import com.aquacare.iotdevice.domain.DeviceMqttCredential;
import com.aquacare.iotdevice.domain.DeviceMqttCredentialStatus;
import java.time.Instant;

/**
 * Phản hồi trả mật khẩu MQTT một lần duy nhất khi quản trị viên cấp mới hoặc cấp lại tài khoản
 * cho thiết bị (OOP-52). Phương thức {@link #toString()} che toàn bộ mật khẩu.
 */
public record DeviceCredentialIssuedResponse(
    String deviceMac,
    String username,
    String password,
    String roleName,
    DeviceMqttCredentialStatus status,
    boolean reissued,
    int rotationCount,
    Instant issuedAt,
    Instant reissuedAt,
    Instant firstConnectedAt,
    Instant revokedAt) {

  public static DeviceCredentialIssuedResponse from(
      DeviceCredentialService.IssuedCredentialResult result) {
    DeviceMqttCredential credential = result.credential();
    return new DeviceCredentialIssuedResponse(
        credential.colonMac(),
        credential.mqttUsername(),
        result.password(),
        credential.roleName(),
        credential.status(),
        result.reissued(),
        credential.rotationCount(),
        credential.issuedAt(),
        credential.reissuedAt(),
        credential.firstConnectedAt(),
        credential.revokedAt());
  }

  @Override
  public String toString() {
    return "DeviceCredentialIssuedResponse[deviceMac="
        + deviceMac
        + ", username="
        + username
        + ", password=[REDACTED], roleName="
        + roleName
        + ", status="
        + status
        + ", reissued="
        + reissued
        + ", rotationCount="
        + rotationCount
        + ", issuedAt="
        + issuedAt
        + ", reissuedAt="
        + reissuedAt
        + ", firstConnectedAt="
        + firstConnectedAt
        + ", revokedAt="
        + revokedAt
        + "]";
  }
}
