package com.aquacare.identity.infrastructure;

import java.time.Instant;
import java.util.UUID;

/** Immutable representation of a row in {@code identity_schema.outbox_events}. */
public record IdentityOutboxEvent(
    UUID id,
    Long sequenceNo,
    String aggregateType,
    String aggregateId,
    String eventType,
    String routingKey,
    String correlationId,
    String payload,
    String status,
    int retryCount,
    String lastError,
    Instant nextRetryAt,
    Instant createdAt,
    Instant publishedAt) {

  public static final String STATUS_PENDING = "PENDING";
  public static final String STATUS_PUBLISHED = "PUBLISHED";
  public static final String STATUS_FAILED = "FAILED";
}
