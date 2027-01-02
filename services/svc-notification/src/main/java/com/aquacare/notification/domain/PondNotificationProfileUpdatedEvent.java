package com.aquacare.notification.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Incoming {@code pond.notification-profile.updated} event payload (V-36, QD-03-02). */
public record PondNotificationProfileUpdatedEvent(
    UUID eventId,
    String eventType,
    Instant occurredAt,
    String correlationId,
    UUID pondId,
    UUID ownerUserId,
    String pondName,
    boolean deleted,
    Map<SensorChannel, List<NotifyChannel>> notifyChannelsByChannel) {

  public static final String EVENT_TYPE = "PondNotificationProfileUpdated";
  public static final String ROUTING_KEY = "pond.notification-profile.updated";
  private static final int MAX_POND_NAME_LENGTH = 120;

  public static PondNotificationProfileUpdatedEvent from(JsonNode root) {
    EventEnvelopeParser.Envelope env = EventEnvelopeParser.readEnvelope(root, EVENT_TYPE);
    UUID pondId = EventEnvelopeParser.requireUuid(root, "pondId");
    UUID ownerUserId = EventEnvelopeParser.requireUuid(root, "ownerUserId");
    String pondName = EventEnvelopeParser.requireText(root, "pondName");
    if (pondName.length() > MAX_POND_NAME_LENGTH) {
      throw new IllegalArgumentException("pondName vượt quá 120 ký tự");
    }
    boolean deleted = EventEnvelopeParser.requireBoolean(root, "deleted");
    JsonNode mapNode = root.get("notifyChannelsByChannel");
    if (mapNode == null || !mapNode.isObject()) {
      throw new IllegalArgumentException("notifyChannelsByChannel phải là JSON object");
    }
    Map<SensorChannel, List<NotifyChannel>> parsed = new EnumMap<>(SensorChannel.class);
    for (Iterator<String> it = mapNode.fieldNames(); it.hasNext(); ) {
      String key = it.next();
      SensorChannel channel;
      try {
        channel = SensorChannel.valueOf(key);
      } catch (IllegalArgumentException ex) {
        throw new IllegalArgumentException("kênh cảm biến không hợp lệ: " + key, ex);
      }
      JsonNode arr = mapNode.get(key);
      if (arr == null || !arr.isArray()) {
        throw new IllegalArgumentException("notifyChannelsByChannel." + key + " phải là mảng");
      }
      EnumSet<NotifyChannel> channels = EnumSet.noneOf(NotifyChannel.class);
      for (JsonNode item : arr) {
        if (!item.isTextual()) {
          throw new IllegalArgumentException("phần tử notifyChannels phải là chuỗi");
        }
        try {
          channels.add(NotifyChannel.valueOf(item.asText()));
        } catch (IllegalArgumentException ex) {
          throw new IllegalArgumentException("kênh thông báo không hợp lệ: " + item.asText(), ex);
        }
      }
      parsed.put(channel, List.copyOf(channels));
    }
    return new PondNotificationProfileUpdatedEvent(
        env.eventId(),
        env.eventType(),
        env.occurredAt(),
        env.correlationId(),
        pondId,
        ownerUserId,
        pondName,
        deleted,
        Map.copyOf(parsed));
  }
}
