package com.aquacare.iotdevice.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Bản ghi siêu dữ liệu tài khoản MQTT động của thiết bị trên bảng {@code
 * iot_device_schema.device_mqtt_credentials} (OOP-52). Không bao giờ lưu mật khẩu hay hàm băm mật
 * khẩu trong CSDL ứng dụng.
 */
public record DeviceMqttCredential(
    String deviceMac,
    String mqttUsername,
    String roleName,
    DeviceMqttCredentialStatus status,
    int rotationCount,
    Instant issuedAt,
    UUID issuedBy,
    Instant reissuedAt,
    UUID reissuedBy,
    Instant firstConnectedAt,
    Instant revokedAt,
    UUID revokedBy,
    Instant createdAt,
    Instant updatedAt) {

  /** Trả về địa chỉ MAC định dạng có dấu hai chấm {@code XX:XX:XX:XX:XX:XX}. */
  public String colonMac() {
    return DeviceMac.parseCompactFormat(deviceMac).colonSeparated();
  }

  /** Tạo tên role Mosquitto Dynamic Security chuẩn cho MAC rút gọn 12 ký tự hex viết hoa. */
  public static String roleNameFor(String compactMac) {
    return "device-" + DeviceMac.parseCompactFormat(compactMac).compact();
  }
}
