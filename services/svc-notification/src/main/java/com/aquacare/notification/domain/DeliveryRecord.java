package com.aquacare.notification.domain;

import java.time.Instant;
import java.util.UUID;

/** Stored per-channel delivery attempt row in {@code notification_schema.notification_deliveries}. */
public record DeliveryRecord(
    UUID id,
    UUID alertId,
    NotifyChannel channel,
    String routingKey,
    String eventType,
    UUID eventId,
    DeliveryStatus status,
    int retryCount,
    int maxRetries,
    Instant nextRetryAt,
    String lastError,
    Instant sentAt,
    Instant dlqPublishedAt,
    Instant createdAt,
    Instant updatedAt) {}
