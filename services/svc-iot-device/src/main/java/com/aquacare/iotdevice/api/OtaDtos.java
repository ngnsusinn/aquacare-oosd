package com.aquacare.iotdevice.api;

import com.aquacare.iotdevice.application.OtaService;
import com.aquacare.iotdevice.domain.DeviceRuntimeState;
import com.aquacare.iotdevice.domain.FirmwareRelease;
import com.aquacare.iotdevice.domain.OtaJob;
import java.time.Instant;
import java.util.UUID;

/** DTO phản hồi JSON cho API phát hành firmware, tiến trình OTA và phiên bản thiết bị (OOP-57). */
public final class OtaDtos {

  private OtaDtos() {}

  public record FirmwareReleaseResponse(
      UUID id,
      String versionTag,
      String targetMcu,
      String releaseNotes,
      String sha256,
      long sizeBytes,
      Instant createdAt) {

    public static FirmwareReleaseResponse from(FirmwareRelease release) {
      return new FirmwareReleaseResponse(
          release.id(),
          release.versionTag(),
          release.targetMcu().name(),
          release.releaseNotes(),
          release.sha256Checksum(),
          release.sizeBytes(),
          release.createdAt());
    }
  }

  public record OtaJobResponse(
      UUID id,
      String deviceMac,
      UUID releaseId,
      String targetMcu,
      String versionTag,
      String status,
      int progressPercent,
      String errorCode,
      String detail,
      String currentEsp32FwVersion,
      String currentStm32FwVersion,
      Instant createdAt,
      Instant expiresAt,
      Instant updatedAt) {

    public static OtaJobResponse from(OtaService.OtaJobView view) {
      OtaJob job = view.job();
      return new OtaJobResponse(
          job.id(),
          job.colonMac(),
          job.releaseId(),
          job.targetMcu().name(),
          job.versionTag(),
          job.status().name(),
          job.progressPercent(),
          job.errorCode(),
          job.detail(),
          view.esp32FwVersion(),
          view.stm32FwVersion(),
          job.createdAt(),
          job.expiresAt(),
          job.updatedAt());
    }
  }

  public record DeviceFirmwareResponse(
      String deviceMac,
      boolean online,
      String esp32FwVersion,
      String stm32FwVersion,
      Instant lastHeartbeatAt,
      Instant updatedAt) {

    public static DeviceFirmwareResponse from(DeviceRuntimeState state) {
      return new DeviceFirmwareResponse(
          state.colonMac(),
          state.online(),
          state.currentFwVersion(),
          state.stm32FwVersion(),
          state.lastHeartbeatAt(),
          state.updatedAt());
    }
  }
}
