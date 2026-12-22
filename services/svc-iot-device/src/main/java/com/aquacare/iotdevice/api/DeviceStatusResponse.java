package com.aquacare.iotdevice.api;

import com.aquacare.iotdevice.application.DeviceStatusSnapshot;
import java.time.Instant;
import java.util.UUID;

/** Phản hồi JSON trạng thái kết nối thiết bị cho giao diện web (FR-MON-001, FR-DEV-002). */
public record DeviceStatusResponse(
    String deviceMac,
    UUID pondId,
    String status,
    boolean online,
    Instant lastHeartbeatAt,
    String fwVersion,
    Integer rssi,
    Long uptimeSec,
    Instant statusChangedAt,
    Instant updatedAt) {

  public static DeviceStatusResponse from(DeviceStatusSnapshot snapshot) {
    return new DeviceStatusResponse(
        snapshot.deviceMac(),
        snapshot.pondId(),
        snapshot.status().name(),
        snapshot.online(),
        snapshot.lastHeartbeatAt(),
        snapshot.fwVersion(),
        snapshot.rssi(),
        snapshot.uptimeSec(),
        snapshot.statusChangedAt(),
        snapshot.updatedAt());
  }
}
