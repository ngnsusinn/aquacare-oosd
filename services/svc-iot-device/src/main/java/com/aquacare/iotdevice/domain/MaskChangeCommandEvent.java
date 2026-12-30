package com.aquacare.iotdevice.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.UUID;

/**
 * Sự kiện {@code SensorMaskChanged} trên {@code pond.sensor-mask.changed} từ {@code
 * svc-pond-config} để chuyển thành lệnh MQTT {@code SET_MASK} (FR-POND-003, OOP-37, OOP-41).
 */
public record MaskChangeCommandEvent(
    UUID eventId,
    String eventType,
    Instant occurredAt,
    String correlationId,
    UUID pondId,
    DeviceMac deviceMac,
    SensorChannel channel,
    boolean samplingEnabled) {

  public static final String EVENT_TYPE = "SensorMaskChanged";

  public static MaskChangeCommandEvent from(JsonNode root) {
    if (root == null || !root.isObject()) {
      throw new IllegalArgumentException("payload không phải JSON object");
    }
    UUID eventId = requireUuid(root, "eventId");
    String eventType = requireNonBlank(root, "eventType");
    if (!EVENT_TYPE.equals(eventType)) {
      throw new IllegalArgumentException("eventType phải là " + EVENT_TYPE);
    }
    Instant occurredAt = requireTimestamp(root, "occurredAt");
    String correlationId = requireNonBlank(root, "correlationId");
    UUID pondId = requireUuid(root, "pondId");
    String rawMac = requireNonBlank(root, "deviceMac");
    DeviceMac deviceMac =
        DeviceMac.isValidColonFormat(rawMac)
            ? DeviceMac.parseColonFormat(rawMac)
            : DeviceMac.parseCompactFormat(rawMac);

    SensorChannel channel = SensorChannel.fromCode(requireNonBlank(root, "channel"));
    if (channel == null) {
      throw new IllegalArgumentException("channel không thuộc PH, TDS, TEMP, LEVEL");
    }

    JsonNode enabledNode = root.get("samplingEnabled");
    if (enabledNode == null || !enabledNode.isBoolean()) {
      throw new IllegalArgumentException("samplingEnabled phải là boolean");
    }
    return new MaskChangeCommandEvent(
        eventId,
        eventType,
        occurredAt,
        correlationId,
        pondId,
        deviceMac,
        channel,
        enabledNode.asBoolean());
  }

  private static String requireNonBlank(JsonNode root, String field) {
    JsonNode node = root.get(field);
    if (node == null || !node.isTextual()) {
      throw new IllegalArgumentException("thiếu hoặc sai kiểu " + field);
    }
    String value = node.asText().trim();
    if (value.isEmpty()) {
      throw new IllegalArgumentException(field + " không được rỗng");
    }
    return value;
  }

  private static UUID requireUuid(JsonNode root, String field) {
    String raw = requireNonBlank(root, field);
    try {
      UUID parsed = UUID.fromString(raw);
      if (!parsed.toString().equalsIgnoreCase(raw)) {
        throw new IllegalArgumentException(field + " không đúng định dạng UUID");
      }
      return parsed;
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException(field + " không đúng định dạng UUID", ex);
    }
  }

  private static Instant requireTimestamp(JsonNode root, String field) {
    String raw = requireNonBlank(root, field);
    try {
      return OffsetDateTime.parse(raw).toInstant();
    } catch (DateTimeParseException ex) {
      throw new IllegalArgumentException(field + " phải là ISO-8601 có múi giờ", ex);
    }
  }
}
