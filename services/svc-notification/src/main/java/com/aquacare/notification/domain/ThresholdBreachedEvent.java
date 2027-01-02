package com.aquacare.notification.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

/** Incoming {@code device.threshold.breached} event payload (AsyncAPI 2.6). */
public record ThresholdBreachedEvent(
    UUID eventId,
    String eventType,
    Instant occurredAt,
    String correlationId,
    UUID pondId,
    SensorChannel channel,
    double value,
    double min,
    double max) {

  public static final String EVENT_TYPE = "ThresholdBreached";
  public static final String ROUTING_KEY = "device.threshold.breached";

  public static ThresholdBreachedEvent from(JsonNode root) {
    EventEnvelopeParser.Envelope env = EventEnvelopeParser.readEnvelope(root, EVENT_TYPE);
    UUID pondId = EventEnvelopeParser.requireUuid(root, "pondId");
    SensorChannel channel = EventEnvelopeParser.requireChannel(root, "channel");
    double value = EventEnvelopeParser.requireFiniteNumber(root, "value");
    double min = EventEnvelopeParser.requireFiniteNumber(root, "min");
    double max = EventEnvelopeParser.requireFiniteNumber(root, "max");
    if (min >= max) {
      throw new IllegalArgumentException("ngưỡng min phải nhỏ hơn max");
    }
    return new ThresholdBreachedEvent(
        env.eventId(),
        env.eventType(),
        env.occurredAt(),
        env.correlationId(),
        pondId,
        channel,
        value,
        min,
        max);
  }
}
