package com.aquacare.notification.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

/** Incoming {@code device.offline} event payload (AsyncAPI 2.6). */
public record DeviceOfflineEvent(
    UUID eventId,
    String eventType,
    Instant occurredAt,
    String correlationId,
    String deviceMac,
    UUID pondId,
    Instant lastHeartbeatAt) {

  public static final String EVENT_TYPE = "DeviceOffline";
  public static final String ROUTING_KEY = "device.offline";

  public static DeviceOfflineEvent from(JsonNode root) {
    EventEnvelopeParser.Envelope env = EventEnvelopeParser.readEnvelope(root, EVENT_TYPE);
    String deviceMac = EventEnvelopeParser.requireText(root, "deviceMac");
    UUID pondId = EventEnvelopeParser.optionalUuid(root, "pondId");
    Instant lastHeartbeatAt = EventEnvelopeParser.requireTimestamp(root, "lastHeartbeatAt");
    return new DeviceOfflineEvent(
        env.eventId(),
        env.eventType(),
        env.occurredAt(),
        env.correlationId(),
        deviceMac,
        pondId,
        lastHeartbeatAt);
  }
}
