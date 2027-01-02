package com.aquacare.iotdevice.domain;

import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

/** Bản ghi gói firmware đã ký trong {@code iot_device_schema.firmware_releases} (OOP-57). */
public record FirmwareRelease(
    UUID id,
    String versionTag,
    TargetMcu targetMcu,
    String releaseNotes,
    String binaryUrl,
    String sha256Checksum,
    long sizeBytes,
    String signatureAlgo,
    boolean published,
    UUID publishedBy,
    Instant createdAt) {

  public static final int SIGNATURE_TRAILER_BYTES = 512;
  public static final int MAX_RELEASE_NOTES_LENGTH = 2000;
  public static final Pattern VERSION_TAG_PATTERN =
      Pattern.compile("^v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$");

  public static String validateVersionTag(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("versionTag là bắt buộc.");
    }
    String trimmed = raw.trim();
    if (trimmed.length() > 32 || !VERSION_TAG_PATTERN.matcher(trimmed).matches()) {
      throw new IllegalArgumentException(
          "versionTag phải theo chuẩn semver, ví dụ v1.2.0 hoặc 1.2.0.");
    }
    return trimmed;
  }

  public static String validateReleaseNotes(String raw) {
    if (raw == null || raw.isBlank()) {
      throw new IllegalArgumentException("releaseNotes là bắt buộc.");
    }
    String trimmed = raw.trim();
    if (trimmed.length() > MAX_RELEASE_NOTES_LENGTH) {
      throw new IllegalArgumentException("releaseNotes không được vượt quá 2000 ký tự.");
    }
    return trimmed;
  }
}
