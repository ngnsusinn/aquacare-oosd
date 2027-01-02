package com.aquacare.notification.domain;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

/** Incoming {@code identity.user-contact.updated} event payload (V-36, QD-03-02). */
public record UserContactUpdatedEvent(
    UUID eventId,
    String eventType,
    Instant occurredAt,
    String correlationId,
    UUID userId,
    String fullName,
    String email) {

  public static final String EVENT_TYPE = "UserContactUpdated";
  public static final String ROUTING_KEY = "identity.user-contact.updated";
  private static final int MAX_NAME_LENGTH = 120;
  private static final int MAX_EMAIL_LENGTH = 254;

  public static UserContactUpdatedEvent from(JsonNode root) {
    EventEnvelopeParser.Envelope env = EventEnvelopeParser.readEnvelope(root, EVENT_TYPE);
    UUID userId = EventEnvelopeParser.requireUuid(root, "userId");
    String fullName = EventEnvelopeParser.requireText(root, "fullName");
    if (fullName.length() > MAX_NAME_LENGTH) {
      throw new IllegalArgumentException("fullName vượt quá 120 ký tự");
    }
    String email = EventEnvelopeParser.requireText(root, "email");
    if (email.length() > MAX_EMAIL_LENGTH || !email.contains("@")) {
      throw new IllegalArgumentException("email không hợp lệ");
    }
    return new UserContactUpdatedEvent(
        env.eventId(), env.eventType(), env.occurredAt(), env.correlationId(), userId, fullName,
        email);
  }
}
