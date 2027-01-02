package com.aquacare.notification.infrastructure;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Tracks consumed {@code eventId} values in {@code notification_schema.processed_events} for
 * idempotent processing (NFR-REL-004).
 */
@Repository
public class ProcessedEventRepository {

  private final JdbcTemplate jdbc;

  public ProcessedEventRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public boolean markProcessedIfNew(
      UUID eventId, String eventType, String routingKey, Instant processedAt) {
    int inserted =
        jdbc.update(
            "INSERT INTO notification_schema.processed_events "
                + "(event_id, event_type, routing_key, processed_at) "
                + "VALUES (?, ?, ?, ?) ON CONFLICT (event_id) DO NOTHING",
            eventId,
            eventType,
            routingKey,
            OffsetDateTime.ofInstant(processedAt, ZoneOffset.UTC));
    return inserted == 1;
  }
}
