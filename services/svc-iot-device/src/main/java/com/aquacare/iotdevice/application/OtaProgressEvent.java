package com.aquacare.iotdevice.application;

import com.aquacare.iotdevice.domain.OtaJob;
import com.aquacare.iotdevice.domain.OtaJobStatus;
import com.aquacare.iotdevice.domain.TargetMcu;
import java.time.Instant;
import java.util.UUID;

/** Bản tin {@code WsOtaProgress} ({@code type: "ota_progress"}) đẩy lên WebSocket (OOP-57). */
public record OtaProgressEvent(
    UUID jobId,
    UUID pondId,
    String deviceMac,
    UUID releaseId,
    TargetMcu targetMcu,
    String versionTag,
    OtaJobStatus status,
    int progressPercent,
    String errorCode,
    String detail,
    String esp32FwVersion,
    String stm32FwVersion,
    Instant updatedAt) {

  public static OtaProgressEvent from(
      OtaJob job, String esp32FwVersion, String stm32FwVersion) {
    return new OtaProgressEvent(
        job.id(),
        job.logicalPondId(),
        job.colonMac(),
        job.releaseId(),
        job.targetMcu(),
        job.versionTag(),
        job.status(),
        job.progressPercent(),
        job.errorCode(),
        job.detail(),
        esp32FwVersion,
        stm32FwVersion,
        job.updatedAt());
  }
}
