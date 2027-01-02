package com.aquacare.iotdevice.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Trạng thái đồng bộ lịch hẹn giờ rơ-le cho một cặp {@code (device_mac, relay_code)} trong {@code
 * iot_device_schema.device_relay_schedules} (OOP-87).
 */
public record DeviceRelayScheduleState(
    String deviceMac,
    RelayCode relayCode,
    UUID logicalPondId,
    List<RelayScheduleEntry> schedules,
    MaskSyncStatus syncStatus,
    String syncCommandId,
    Instant scheduleUpdatedAt,
    Instant updatedAt) {

  public DeviceRelayScheduleState {
    schedules = schedules == null ? List.of() : List.copyOf(schedules);
  }
}
