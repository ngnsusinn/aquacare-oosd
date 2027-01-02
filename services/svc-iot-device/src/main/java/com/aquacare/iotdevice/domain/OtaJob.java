package com.aquacare.iotdevice.domain;

import java.time.Instant;
import java.util.UUID;

/** Bản ghi tác vụ OTA trong {@code iot_device_schema.ota_jobs} (SRS B.2, FR-DEV-003, OOP-57). */
public record OtaJob(
    UUID id,
    String deviceMac,
    UUID logicalPondId,
    UUID releaseId,
    String commandId,
    TargetMcu targetMcu,
    String versionTag,
    OtaJobStatus status,
    int progressPercent,
    String errorCode,
    String detail,
    UUID actorUserId,
    String correlationId,
    Instant downloadExpiresAt,
    Instant expiresAt,
    Instant createdAt,
    Instant updatedAt,
    Instant completedAt) {

  public String colonMac() {
    return DeviceMac.parseCompactFormat(deviceMac).colonSeparated();
  }

  public boolean isExpiredAt(Instant now) {
    return !now.isBefore(expiresAt);
  }

  public boolean isDownloadExpiredAt(Instant now) {
    return !now.isBefore(downloadExpiresAt);
  }
}
