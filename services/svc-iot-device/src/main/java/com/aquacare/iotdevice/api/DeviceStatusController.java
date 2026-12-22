package com.aquacare.iotdevice.api;

import com.aquacare.iotdevice.application.DeviceRuntimeService;
import com.aquacare.iotdevice.application.DeviceValidationException;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API cung cấp trạng thái kết nối Online/Offline, lần thấy heartbeat cuối và phiên bản
 * firmware của thiết bị cho giao diện web (FR-MON-001, FR-DEV-002, OOP-29).
 */
@RestController
@RequestMapping("/api/v1/devices")
public class DeviceStatusController {

  private final DeviceRuntimeService deviceRuntimeService;

  public DeviceStatusController(DeviceRuntimeService deviceRuntimeService) {
    this.deviceRuntimeService = deviceRuntimeService;
  }

  @GetMapping("/{mac}/status")
  public DeviceStatusResponse getStatusByMac(@PathVariable("mac") String mac) {
    return DeviceStatusResponse.from(deviceRuntimeService.getStatusByMac(mac));
  }

  @GetMapping("/status")
  public DeviceStatusResponse getStatusByPond(
      @RequestParam(name = "pondId", required = false) String rawPondId) {
    UUID pondId = parseUuid(rawPondId);
    return DeviceStatusResponse.from(deviceRuntimeService.getStatusByPondId(pondId));
  }

  private static UUID parseUuid(String rawPondId) {
    if (rawPondId == null || rawPondId.isBlank()) {
      throw new DeviceValidationException("INVALID_POND_ID", "Thiếu tham số pondId.");
    }
    String trimmed = rawPondId.trim();
    try {
      UUID parsed = UUID.fromString(trimmed);
      if (!parsed.toString().equalsIgnoreCase(trimmed)) {
        throw new DeviceValidationException(
            "INVALID_POND_ID", "Tham số pondId phải đúng định dạng UUID.");
      }
      return parsed;
    } catch (IllegalArgumentException ex) {
      throw new DeviceValidationException(
          "INVALID_POND_ID", "Tham số pondId phải đúng định dạng UUID.");
    }
  }
}
