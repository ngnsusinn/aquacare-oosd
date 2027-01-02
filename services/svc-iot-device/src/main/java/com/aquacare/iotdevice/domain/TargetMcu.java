package com.aquacare.iotdevice.domain;

/** Vi điều khiển đích của gói firmware OTA (contracts/openapi.yaml, SRS FR-DEV-003). */
public enum TargetMcu {
  ESP32,
  STM32_BUNDLE;

  public static TargetMcu parseStrict(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("targetMcu là bắt buộc (ESP32 hoặc STM32_BUNDLE).");
    }
    return switch (raw.trim()) {
      case "ESP32" -> ESP32;
      case "STM32_BUNDLE" -> STM32_BUNDLE;
      default -> throw new IllegalArgumentException(
          "targetMcu chỉ chấp nhận ESP32 hoặc STM32_BUNDLE.");
    };
  }
}
