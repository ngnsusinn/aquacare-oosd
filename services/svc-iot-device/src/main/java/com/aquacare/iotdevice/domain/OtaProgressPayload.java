package com.aquacare.iotdevice.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;

/**
 * Bản tin tiến trình OTA từ bo mạch trên {@code aquacare/nodes/{mac}/ota-progress} (AsyncAPI
 * 0.2.4, OOP-57).
 */
public record OtaProgressPayload(
    UUID jobId,
    String commandId,
    OtaJobStatus status,
    Integer progressPercent,
    String errorCode,
    String detail,
    String esp32FwVersion,
    String stm32FwVersion,
    Instant reportedAt) {

  private static final int MAX_ID_OR_CODE_LENGTH = 64;
  private static final int MAX_DETAIL_LENGTH = 255;

  public static OtaProgressPayload from(JsonNode root) {
    if (root == null || !root.isObject()) {
      throw new IllegalArgumentException("payload ota-progress không phải JSON object");
    }
    UUID jobId = parseRequiredUuid(root, "jobId");
    String commandId = parseOptionalTrimmed(root, "commandId", MAX_ID_OR_CODE_LENGTH, false);
    JsonNode statusNode = root.get("status");
    if (statusNode == null || !statusNode.isTextual()) {
      throw new IllegalArgumentException("thiếu hoặc sai kiểu status");
    }
    OtaJobStatus status = OtaJobStatus.parseProgressStatus(statusNode.asText());
    Integer progress = parseOptionalProgress(root);
    String errorCode = parseOptionalTrimmed(root, "errorCode", MAX_ID_OR_CODE_LENGTH, false);
    String detail = parseOptionalTrimmed(root, "detail", MAX_DETAIL_LENGTH, true);
    String esp32Fw = parseOptionalTrimmed(root, "esp32FwVersion", MAX_ID_OR_CODE_LENGTH, false);
    String stm32Fw = parseOptionalTrimmed(root, "stm32FwVersion", MAX_ID_OR_CODE_LENGTH, false);
    Instant reportedAt = parseOptionalInstant(root, "reportedAt");
    return new OtaProgressPayload(
        jobId, commandId, status, progress, errorCode, detail, esp32Fw, stm32Fw, reportedAt);
  }

  private static UUID parseRequiredUuid(JsonNode root, String field) {
    JsonNode node = root.get(field);
    if (node == null || !node.isTextual()) {
      throw new IllegalArgumentException("thiếu hoặc sai kiểu " + field);
    }
    String raw = node.asText().trim();
    try {
      UUID parsed = UUID.fromString(raw);
      if (!parsed.toString().equalsIgnoreCase(raw)) {
        throw new IllegalArgumentException();
      }
      return parsed;
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException(field + " phải là UUID hợp lệ");
    }
  }

  private static Integer parseOptionalProgress(JsonNode root) {
    JsonNode node = root.get("progressPercent");
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isIntegralNumber() || !node.canConvertToInt()) {
      throw new IllegalArgumentException("progressPercent phải là số nguyên");
    }
    int value = node.asInt();
    if (value < 0 || value > 100) {
      throw new IllegalArgumentException("progressPercent phải nằm trong [0, 100]");
    }
    return value;
  }

  private static String parseOptionalTrimmed(
      JsonNode root, String field, int maxLength, boolean truncate) {
    JsonNode node = root.get(field);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isTextual()) {
      throw new IllegalArgumentException(field + " phải là chuỗi");
    }
    String trimmed = node.asText().trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    if (trimmed.length() > maxLength) {
      if (truncate) {
        return trimmed.substring(0, maxLength);
      }
      throw new IllegalArgumentException(field + " không được vượt quá " + maxLength + " ký tự");
    }
    return trimmed;
  }

  private static Instant parseOptionalInstant(JsonNode root, String field) {
    JsonNode node = root.get(field);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isTextual()) {
      throw new IllegalArgumentException(field + " phải là chuỗi ISO-8601");
    }
    try {
      return Instant.parse(node.asText().trim());
    } catch (DateTimeParseException ex) {
      throw new IllegalArgumentException(field + " phải là thời gian ISO-8601 hợp lệ");
    }
  }
}
