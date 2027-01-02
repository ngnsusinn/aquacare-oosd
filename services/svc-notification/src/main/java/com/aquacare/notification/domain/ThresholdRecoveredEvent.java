package com.aquacare.notification.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

/** Incoming {@code device.threshold.recovered} event payload (AsyncAPI 2.6). */
public record ThresholdRecoveredEvent(
    UUID eventId,
    String eventType,
    Instant occurredAt,
    String correlationId,
    UUID pondId,
    SensorChannel channel,
    double value) {

  public static final String EVENT_TYPE = "ThresholdRecovered";
  public static final String ROUTING_KEY = "device.threshold.recovered";

  public static ThresholdRecoveredEvent from(JsonNode root) {
    EventEnvelopeParser.Envelope env = EventEnvelopeParser.readEnvelope(root, EVENT_TYPE);
    UUID pondId = EventEnvelopeParser.requireUuid(root, "pondId");
    SensorChannel channel = EventEnvelopeParser.requireChannel(root, "channel");
    double value = EventEnvelopeParser.requireFiniteNumber(root, "value");
    return new ThresholdRecoveredEvent(
        env.eventId(),
        env.eventType(),
        env.occurredAt(),
        env.correlationId(),
        pondId,
        channel,
        value);
  }
}
