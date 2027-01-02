package com.aquacare.notification.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

/** Incoming {@code pond.sensor-mask.changed} event payload (AsyncAPI 2.6, r5122816262). */
public record SensorMaskChangedEvent(
    UUID eventId,
    String eventType,
    Instant occurredAt,
    String correlationId,
    UUID pondId,
    String deviceMac,
    SensorChannel channel,
    boolean samplingEnabled) {

  public static final String EVENT_TYPE = "SensorMaskChanged";
  public static final String ROUTING_KEY = "pond.sensor-mask.changed";

  public static SensorMaskChangedEvent from(JsonNode root) {
    EventEnvelopeParser.Envelope env = EventEnvelopeParser.readEnvelope(root, EVENT_TYPE);
    UUID pondId = EventEnvelopeParser.requireUuid(root, "pondId");
    String deviceMac = EventEnvelopeParser.requireText(root, "deviceMac");
    SensorChannel channel = EventEnvelopeParser.requireChannel(root, "channel");
    boolean samplingEnabled = EventEnvelopeParser.requireBoolean(root, "samplingEnabled");
    return new SensorMaskChangedEvent(
        env.eventId(),
        env.eventType(),
        env.occurredAt(),
        env.correlationId(),
        pondId,
        deviceMac,
        channel,
        samplingEnabled);
  }
}
