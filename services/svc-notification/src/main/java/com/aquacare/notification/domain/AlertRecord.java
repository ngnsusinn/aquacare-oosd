package com.aquacare.notification.domain;

import java.time.Instant;
import java.util.UUID;

/** Stored alert entity mapped to {@code notification_schema.alerts} and REST/WS responses. */
public record AlertRecord(
    UUID id,
    UUID eventId,
    UUID ownerUserId,
    UUID pondId,
    String pondName,
    String deviceMac,
    AlertSource source,
    AlertEventType eventType,
    SensorChannel channel,
    AlertSeverity severity,
    String message,
    Instant eventOccurredAt,
    Instant triggeredAt,
    boolean isRead,
    Instant readAt,
    String correlationId) {}
