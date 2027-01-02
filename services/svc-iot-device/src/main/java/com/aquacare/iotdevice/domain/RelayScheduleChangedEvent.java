package com.aquacare.iotdevice.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Sự kiện {@code RelayScheduleChanged} từ {@code svc-pond-config} trên routing key {@code
 * pond.relay-schedule.changed} (contracts/asyncapi.yaml, OOP-87).
 */
public record RelayScheduleChangedEvent(
    UUID eventId,
    String eventType,
    Instant occurredAt,
    String correlationId,
    UUID pondId,
    DeviceMac deviceMac,
    RelayCode relay,
    List<RelayScheduleEntry> schedules) {

  public static final String EVENT_TYPE = "RelayScheduleChanged";
  public static final String ROUTING_KEY = "pond.relay-schedule.changed";

  public RelayScheduleChangedEvent {
    schedules = schedules == null ? List.of() : List.copyOf(schedules);
  }

  public static RelayScheduleChangedEvent from(JsonNode root) {
    EventJsonReader.Envelope envelope = EventJsonReader.readEnvelope(root, EVENT_TYPE);
    UUID pondId = EventJsonReader.requireUuid(root, "pondId");
    DeviceMac deviceMac = DeviceMac.parseColonFormat(EventJsonReader.requireText(root, "deviceMac"));
    String rawRelay = EventJsonReader.requireText(root, "relay");
    RelayCode relay = RelayCode.parseStrict(rawRelay);
    JsonNode schedulesNode = root.get("schedules");
    if (schedulesNode == null || !schedulesNode.isArray()) {
      throw new IllegalArgumentException("Trường schedules phải là mảng");
    }
    List<RelayScheduleEntry> entries = new ArrayList<>(schedulesNode.size());
    for (JsonNode item : schedulesNode) {
      if (item == null || !item.isObject()) {
        throw new IllegalArgumentException("Mỗi phần tử schedules phải là đối tượng JSON");
      }
      String startTime = EventJsonReader.requireText(item, "startTime");
      JsonNode durNode = item.get("durationSeconds");
      if (durNode == null || !durNode.isIntegralNumber() || !durNode.canConvertToInt()) {
        throw new IllegalArgumentException("durationSeconds phải là số nguyên hợp lệ");
      }
      JsonNode daysNode = item.get("daysOfWeek");
      if (daysNode == null || !daysNode.isArray() || daysNode.isEmpty()) {
        throw new IllegalArgumentException("daysOfWeek phải là mảng không rỗng");
      }
      List<Integer> days = new ArrayList<>(daysNode.size());
      for (JsonNode d : daysNode) {
        if (!d.isIntegralNumber() || !d.canConvertToInt()) {
          throw new IllegalArgumentException("daysOfWeek chỉ chứa số nguyên 1..7");
        }
        days.add(d.intValue());
      }
      entries.add(new RelayScheduleEntry(startTime, durNode.intValue(), days));
    }
    return new RelayScheduleChangedEvent(
        envelope.eventId(),
        envelope.eventType(),
        envelope.occurredAt(),
        envelope.correlationId(),
        pondId,
        deviceMac,
        relay,
        entries);
  }
}
