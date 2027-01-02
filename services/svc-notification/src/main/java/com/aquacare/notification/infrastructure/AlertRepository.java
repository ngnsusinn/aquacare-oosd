package com.aquacare.notification.infrastructure;

import com.aquacare.notification.domain.AlertEventType;
import com.aquacare.notification.domain.AlertRecord;
import com.aquacare.notification.domain.AlertSeverity;
import com.aquacare.notification.domain.AlertSource;
import com.aquacare.notification.domain.DeliveryRecord;
import com.aquacare.notification.domain.DeliveryStatus;
import com.aquacare.notification.domain.NotifyChannel;
import com.aquacare.notification.domain.SensorChannel;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Repository;

/**
 * JDBC repository for {@code pending_alert_events}, {@code alert_incident_states}, {@code alerts},
 * {@code notification_deliveries} (with lease fencing tokens), and {@code dlq_outbox}.
 */
@Repository
public class AlertRepository {

  private static final String ALERT_COLUMNS =
      "id, event_id, owner_user_id, logical_pond_id, pond_name, device_mac, alert_source, "
          + "event_type, channel_code, severity, message, event_occurred_at, triggered_at, "
          + "is_read, read_at, correlation_id";

  private static final String DELIVERY_COLUMNS =
      "d.id, d.alert_id, d.delivery_channel, d.routing_key, d.event_type, d.event_id, "
          + "d.delivery_status, d.retry_count, d.max_retries, d.next_retry_at, d.last_error, "
          + "d.sent_at, d.dlq_published_at, d.created_at, d.updated_at";

  private static final String INCIDENT_COLUMNS =
      "incident_key, active, last_notified_at, last_severity, last_event_occurred_at, "
          + "next_reminder_at, reminder_count, pond_id, channel_code, device_mac, last_value, "
          + "last_min, last_max, last_correlation_id";

  private final JdbcTemplate jdbc;

  public AlertRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  // ---- pending_alert_events (r5121719705) ----

  public void insertPendingEvent(
      UUID eventId,
      UUID pondId,
      String eventType,
      String routingKey,
      String payloadJson,
      String correlationId,
      Instant eventOccurredAt,
      Instant receivedAt) {
    jdbc.update(
        "INSERT INTO notification_schema.pending_alert_events "
            + "(event_id, pond_id, event_type, routing_key, payload, correlation_id, "
            + "event_occurred_at, received_at) "
            + "VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, ?) "
            + "ON CONFLICT (event_id) DO NOTHING",
        eventId,
        pondId,
        eventType,
        routingKey,
        payloadJson,
        correlationId,
        toUtc(eventOccurredAt),
        toUtc(receivedAt));
  }

  public List<UUID> findReadyPendingPondIds(UUID pondId, int limit) {
    if (pondId != null) {
      return jdbc.query(
          "SELECT DISTINCT p.pond_id FROM notification_schema.pending_alert_events p "
              + "JOIN notification_schema.pond_notification_projection proj "
              + "ON proj.pond_id = p.pond_id "
              + "WHERE p.pond_id = ? "
              + "ORDER BY p.pond_id ASC "
              + "LIMIT ?",
          (rs, rowNum) -> rs.getObject("pond_id", UUID.class),
          pondId,
          limit);
    }
    return jdbc.query(
        "SELECT DISTINCT p.pond_id FROM notification_schema.pending_alert_events p "
            + "JOIN notification_schema.pond_notification_projection proj "
            + "ON proj.pond_id = p.pond_id "
            + "ORDER BY p.pond_id ASC "
            + "LIMIT ?",
        (rs, rowNum) -> rs.getObject("pond_id", UUID.class),
        limit);
  }

  public boolean tryLockPondReplay(UUID pondId) {
    Boolean locked =
        jdbc.queryForObject(
            "SELECT pg_try_advisory_xact_lock("
                + "hashtextextended('pending_alert_replay:' || ?, 0))",
            Boolean.class,
            pondId.toString());
    return Boolean.TRUE.equals(locked);
  }

  public List<PendingAlertRow> findPendingEventsForPond(UUID pondId, int limit) {
    return jdbc.query(
        "SELECT p.event_id, p.pond_id, p.event_type, p.routing_key, p.payload::text AS payload, "
            + "p.correlation_id, p.event_occurred_at, p.received_at "
            + "FROM notification_schema.pending_alert_events p "
            + "JOIN notification_schema.pond_notification_projection proj "
            + "ON proj.pond_id = p.pond_id "
            + "WHERE p.pond_id = ? "
            + "ORDER BY p.event_occurred_at ASC, p.received_at ASC, p.event_id ASC "
            + "LIMIT ? "
            + "FOR UPDATE OF p",
        (rs, rowNum) ->
            new PendingAlertRow(
                rs.getObject("event_id", UUID.class),
                rs.getObject("pond_id", UUID.class),
                rs.getString("event_type"),
                rs.getString("routing_key"),
                rs.getString("payload"),
                rs.getString("correlation_id"),
                toInstant(rs.getObject("event_occurred_at", OffsetDateTime.class)),
                toInstant(rs.getObject("received_at", OffsetDateTime.class))),
        pondId,
        limit);
  }

  public void deletePendingEvent(UUID eventId) {
    jdbc.update("DELETE FROM notification_schema.pending_alert_events WHERE event_id = ?", eventId);
  }

  // ---- alert_incident_states (r5121719708, r5121719717) ----

  public IncidentState ensureAndLockIncidentState(String incidentKey, Instant now) {
    jdbc.update(
        "INSERT INTO notification_schema.alert_incident_states "
            + "(incident_key, active, last_notified_at, last_severity, last_event_occurred_at, "
            + "updated_at) "
            + "VALUES (?, FALSE, ?, 'INFO', ?, ?) "
            + "ON CONFLICT (incident_key) DO NOTHING",
        incidentKey,
        toUtc(Instant.EPOCH),
        toUtc(Instant.EPOCH),
        toUtc(now));
    return jdbc.queryForObject(
        "SELECT "
            + INCIDENT_COLUMNS
            + " FROM notification_schema.alert_incident_states "
            + "WHERE incident_key = ? FOR UPDATE",
        AlertRepository::mapIncident,
        incidentKey);
  }

  public void updateIncidentState(IncidentState state, Instant now) {
    jdbc.update(
        "UPDATE notification_schema.alert_incident_states SET "
            + "active = ?, "
            + "last_notified_at = ?, "
            + "last_severity = ?, "
            + "last_event_occurred_at = ?, "
            + "next_reminder_at = ?, "
            + "reminder_count = ?, "
            + "pond_id = ?, "
            + "channel_code = ?, "
            + "device_mac = ?, "
            + "last_value = ?, "
            + "last_min = ?, "
            + "last_max = ?, "
            + "last_correlation_id = ?, "
            + "updated_at = ? "
            + "WHERE incident_key = ?",
        state.active(),
        toUtc(state.lastNotifiedAt()),
        state.lastSeverity().name(),
        toUtc(state.lastEventOccurredAt()),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(state.nextReminderAt())),
        state.reminderCount(),
        new SqlParameterValue(Types.OTHER, state.pondId()),
        new SqlParameterValue(
            Types.VARCHAR, state.channel() == null ? null : state.channel().name()),
        new SqlParameterValue(Types.VARCHAR, state.deviceMac()),
        new SqlParameterValue(Types.DOUBLE, state.lastValue()),
        new SqlParameterValue(Types.DOUBLE, state.lastMin()),
        new SqlParameterValue(Types.DOUBLE, state.lastMax()),
        new SqlParameterValue(Types.VARCHAR, state.lastCorrelationId()),
        toUtc(now),
        state.incidentKey());
  }

  public List<IncidentState> lockDueReminders(Instant now, int limit) {
    return jdbc.query(
        "SELECT "
            + INCIDENT_COLUMNS
            + " FROM notification_schema.alert_incident_states "
            + "WHERE active = TRUE "
            + "AND next_reminder_at IS NOT NULL "
            + "AND next_reminder_at <= ? "
            + "ORDER BY next_reminder_at ASC "
            + "LIMIT ? "
            + "FOR UPDATE SKIP LOCKED",
        AlertRepository::mapIncident,
        toUtc(now),
        limit);
  }

  public void cancelRemindersForPond(UUID pondId, Instant now) {
    jdbc.update(
        "UPDATE notification_schema.alert_incident_states "
            + "SET active = FALSE, next_reminder_at = NULL, updated_at = ? "
            + "WHERE pond_id = ? AND active = TRUE",
        toUtc(now),
        pondId);
  }

  // ---- alerts ----

  public void insertAlert(AlertRecord alert) {
    jdbc.update(
        "INSERT INTO notification_schema.alerts ("
            + ALERT_COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        alert.id(),
        alert.eventId(),
        alert.ownerUserId(),
        alert.pondId(),
        new SqlParameterValue(Types.VARCHAR, alert.pondName()),
        new SqlParameterValue(Types.VARCHAR, alert.deviceMac()),
        alert.source().name(),
        alert.eventType().name(),
        new SqlParameterValue(
            Types.VARCHAR, alert.channel() == null ? null : alert.channel().name()),
        alert.severity().name(),
        alert.message(),
        toUtc(alert.eventOccurredAt()),
        toUtc(alert.triggeredAt()),
        alert.isRead(),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(alert.readAt())),
        alert.correlationId());
  }

  public Optional<AlertRecord> findAlertById(UUID alertId) {
    return jdbc.query(
            "SELECT " + ALERT_COLUMNS + " FROM notification_schema.alerts WHERE id = ?",
            AlertRepository::mapAlert,
            alertId)
        .stream()
        .findFirst();
  }

  public List<AlertRecord> findAlerts(
      UUID ownerUserId,
      UUID pondId,
      Instant fromInclusive,
      Instant toExclusive,
      AlertSeverity severity,
      Boolean isRead) {
    StringBuilder sql =
        new StringBuilder(
            "SELECT " + ALERT_COLUMNS + " FROM notification_schema.alerts WHERE owner_user_id = ?");
    List<Object> args = new ArrayList<>();
    args.add(ownerUserId);
    if (pondId != null) {
      sql.append(" AND logical_pond_id = ?");
      args.add(pondId);
    }
    if (fromInclusive != null) {
      sql.append(" AND triggered_at >= ?");
      args.add(toUtc(fromInclusive));
    }
    if (toExclusive != null) {
      sql.append(" AND triggered_at < ?");
      args.add(toUtc(toExclusive));
    }
    if (severity != null) {
      sql.append(" AND severity = ?");
      args.add(severity.name());
    }
    if (isRead != null) {
      sql.append(" AND is_read = ?");
      args.add(isRead);
    }
    sql.append(" ORDER BY triggered_at DESC, id DESC");
    return jdbc.query(sql.toString(), AlertRepository::mapAlert, args.toArray());
  }

  public Optional<AlertRecord> markRead(UUID alertId, Instant readAt) {
    jdbc.update(
        "UPDATE notification_schema.alerts "
            + "SET is_read = TRUE, read_at = COALESCE(read_at, ?) "
            + "WHERE id = ? AND is_read = FALSE",
        toUtc(readAt),
        alertId);
    return findAlertById(alertId);
  }

  public int markAllRead(UUID ownerUserId, UUID pondId, Instant readAt) {
    if (pondId != null) {
      return jdbc.update(
          "UPDATE notification_schema.alerts "
              + "SET is_read = TRUE, read_at = COALESCE(read_at, ?) "
              + "WHERE owner_user_id = ? AND logical_pond_id = ? AND is_read = FALSE",
          toUtc(readAt),
          ownerUserId,
          pondId);
    }
    return jdbc.update(
        "UPDATE notification_schema.alerts "
            + "SET is_read = TRUE, read_at = COALESCE(read_at, ?) "
            + "WHERE owner_user_id = ? AND is_read = FALSE",
        toUtc(readAt),
        ownerUserId);
  }

  // ---- notification_deliveries with lease fencing (r5121719723, r5121719727) ----

  public void insertDelivery(DeliveryRecord delivery) {
    jdbc.update(
        "INSERT INTO notification_schema.notification_deliveries "
            + "(id, alert_id, delivery_channel, routing_key, event_type, event_id, "
            + "delivery_status, retry_count, max_retries, next_retry_at, last_error, "
            + "sent_at, dlq_published_at, created_at, updated_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        delivery.id(),
        delivery.alertId(),
        delivery.channel().name(),
        delivery.routingKey(),
        delivery.eventType(),
        delivery.eventId(),
        delivery.status().name(),
        delivery.retryCount(),
        delivery.maxRetries(),
        toUtc(delivery.nextRetryAt()),
        new SqlParameterValue(Types.VARCHAR, delivery.lastError()),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(delivery.sentAt())),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(delivery.dlqPublishedAt())),
        toUtc(delivery.createdAt()),
        toUtc(delivery.updatedAt()));
  }

  public List<ClaimedDelivery> claimDueDeliveries(
      NotifyChannel channel, Instant now, Instant leaseUntil, int limit) {
    return jdbc.query(
        "WITH claimed AS ("
            + "SELECT d.id FROM notification_schema.notification_deliveries d "
            + "WHERE d.delivery_status IN ('PENDING', 'RETRYING') "
            + "AND d.delivery_channel = ? "
            + "AND d.next_retry_at <= ? "
            + "AND (d.lease_until IS NULL OR d.lease_until <= ?) "
            + "ORDER BY d.next_retry_at ASC, d.created_at ASC "
            + "LIMIT ? "
            + "FOR UPDATE OF d SKIP LOCKED"
            + ") "
            + "UPDATE notification_schema.notification_deliveries d "
            + "SET lease_token = gen_random_uuid(), lease_until = ?, updated_at = ? "
            + "FROM claimed "
            + "WHERE d.id = claimed.id "
            + "RETURNING "
            + DELIVERY_COLUMNS
            + ", d.lease_token",
        (rs, rowNum) ->
            new ClaimedDelivery(mapDelivery(rs, rowNum), rs.getObject("lease_token", UUID.class)),
        channel.name(),
        toUtc(now),
        toUtc(now),
        limit,
        toUtc(leaseUntil),
        toUtc(now));
  }

  public boolean renewLease(UUID id, UUID leaseToken, Instant now, Instant leaseUntil) {
    int updated =
        jdbc.update(
            "UPDATE notification_schema.notification_deliveries "
                + "SET lease_until = ?, updated_at = ? "
                + "WHERE id = ? AND lease_token = ? "
                + "AND delivery_status IN ('PENDING', 'RETRYING') "
                + "AND lease_until > ?",
            toUtc(leaseUntil),
            toUtc(now),
            id,
            leaseToken,
            toUtc(now));
    return updated == 1;
  }

  public void releaseLease(UUID id, UUID leaseToken, Instant now) {
    jdbc.update(
        "UPDATE notification_schema.notification_deliveries "
            + "SET lease_token = NULL, lease_until = NULL, updated_at = ? "
            + "WHERE id = ? AND lease_token = ? "
            + "AND delivery_status IN ('PENDING', 'RETRYING')",
        toUtc(now),
        id,
        leaseToken);
  }

  public boolean markDeliverySent(UUID id, UUID leaseToken, Instant sentAt) {
    return jdbc.update(
            "UPDATE notification_schema.notification_deliveries "
                + "SET delivery_status = 'SENT', sent_at = ?, last_error = NULL, "
                + "lease_token = NULL, lease_until = NULL, updated_at = ? "
                + "WHERE id = ? AND lease_token = ? "
                + "AND delivery_status IN ('PENDING', 'RETRYING')",
            toUtc(sentAt),
            toUtc(sentAt),
            id,
            leaseToken)
        == 1;
  }

  public boolean markDeliverySkipped(UUID id, UUID leaseToken, String reason, Instant now) {
    return jdbc.update(
            "UPDATE notification_schema.notification_deliveries "
                + "SET delivery_status = 'SKIPPED', last_error = ?, "
                + "lease_token = NULL, lease_until = NULL, updated_at = ? "
                + "WHERE id = ? AND lease_token = ? "
                + "AND delivery_status IN ('PENDING', 'RETRYING')",
            new SqlParameterValue(Types.VARCHAR, reason),
            toUtc(now),
            id,
            leaseToken)
        == 1;
  }

  public boolean markDeliveryRetrying(
      UUID id, UUID leaseToken, int retryCount, String error, Instant nextRetryAt, Instant now) {
    return jdbc.update(
            "UPDATE notification_schema.notification_deliveries "
                + "SET delivery_status = 'RETRYING', retry_count = ?, last_error = ?, "
                + "next_retry_at = ?, lease_token = NULL, lease_until = NULL, updated_at = ? "
                + "WHERE id = ? AND lease_token = ? "
                + "AND delivery_status IN ('PENDING', 'RETRYING')",
            retryCount,
            new SqlParameterValue(Types.VARCHAR, error),
            toUtc(nextRetryAt),
            toUtc(now),
            id,
            leaseToken)
        == 1;
  }

  public boolean markDeliveryDlqFailed(
      UUID id, UUID leaseToken, int retryCount, String error, Instant now) {
    return jdbc.update(
            "UPDATE notification_schema.notification_deliveries "
                + "SET delivery_status = 'DLQ_FAILED', retry_count = ?, last_error = ?, "
                + "dlq_published_at = NULL, lease_token = NULL, lease_until = NULL, updated_at = ? "
                + "WHERE id = ? AND lease_token = ? "
                + "AND delivery_status IN ('PENDING', 'RETRYING')",
            retryCount,
            new SqlParameterValue(Types.VARCHAR, error),
            toUtc(now),
            id,
            leaseToken)
        == 1;
  }

  // ---- dlq_outbox (r5121719712) ----

  public void insertDlqOutbox(
      UUID id,
      UUID deliveryId,
      String exchangeName,
      String routingKey,
      String correlationId,
      String payloadJson,
      Instant now) {
    jdbc.update(
        "INSERT INTO notification_schema.dlq_outbox "
            + "(id, delivery_id, exchange_name, routing_key, correlation_id, payload, status, "
            + "retry_count, next_retry_at, created_at) "
            + "VALUES (?, ?, ?, ?, ?, ?::jsonb, 'PENDING', 0, ?, ?) "
            + "ON CONFLICT (delivery_id) DO NOTHING",
        id,
        deliveryId,
        exchangeName,
        routingKey,
        correlationId,
        payloadJson,
        toUtc(now),
        toUtc(now));
  }

  public List<DlqOutboxRow> lockDueDlqOutbox(Instant now, int limit) {
    return jdbc.query(
        "SELECT id, delivery_id, exchange_name, routing_key, correlation_id, "
            + "payload::text AS payload, retry_count "
            + "FROM notification_schema.dlq_outbox "
            + "WHERE status = 'PENDING' AND next_retry_at <= ? "
            + "ORDER BY next_retry_at ASC, created_at ASC "
            + "LIMIT ? "
            + "FOR UPDATE SKIP LOCKED",
        (rs, rowNum) ->
            new DlqOutboxRow(
                rs.getObject("id", UUID.class),
                rs.getObject("delivery_id", UUID.class),
                rs.getString("exchange_name"),
                rs.getString("routing_key"),
                rs.getString("correlation_id"),
                rs.getString("payload"),
                rs.getInt("retry_count")),
        toUtc(now),
        limit);
  }

  public void markDlqOutboxPublished(UUID id, UUID deliveryId, Instant publishedAt) {
    jdbc.update(
        "UPDATE notification_schema.dlq_outbox "
            + "SET status = 'PUBLISHED', published_at = ?, last_error = NULL "
            + "WHERE id = ?",
        toUtc(publishedAt),
        id);
    jdbc.update(
        "UPDATE notification_schema.notification_deliveries "
            + "SET dlq_published_at = ?, updated_at = ? "
            + "WHERE id = ?",
        toUtc(publishedAt),
        toUtc(publishedAt),
        deliveryId);
  }

  public void recordDlqOutboxFailure(
      UUID id, int retryCount, String error, Instant nextRetryAt) {
    jdbc.update(
        "UPDATE notification_schema.dlq_outbox "
            + "SET retry_count = ?, last_error = ?, next_retry_at = ? "
            + "WHERE id = ?",
        retryCount,
        new SqlParameterValue(Types.VARCHAR, error),
        toUtc(nextRetryAt),
        id);
  }

  // ---- mappers ----

  private static IncidentState mapIncident(ResultSet rs, int rowNum) throws SQLException {
    String channelRaw = rs.getString("channel_code");
    Double lastValue = rs.getObject("last_value", Double.class);
    Double lastMin = rs.getObject("last_min", Double.class);
    Double lastMax = rs.getObject("last_max", Double.class);
    return new IncidentState(
        rs.getString("incident_key"),
        rs.getBoolean("active"),
        toInstant(rs.getObject("last_notified_at", OffsetDateTime.class)),
        AlertSeverity.valueOf(rs.getString("last_severity")),
        toInstant(rs.getObject("last_event_occurred_at", OffsetDateTime.class)),
        toInstant(rs.getObject("next_reminder_at", OffsetDateTime.class)),
        rs.getInt("reminder_count"),
        rs.getObject("pond_id", UUID.class),
        channelRaw == null ? null : SensorChannel.valueOf(channelRaw),
        rs.getString("device_mac"),
        lastValue,
        lastMin,
        lastMax,
        rs.getString("last_correlation_id"));
  }

  private static AlertRecord mapAlert(ResultSet rs, int rowNum) throws SQLException {
    String channelRaw = rs.getString("channel_code");
    return new AlertRecord(
        rs.getObject("id", UUID.class),
        rs.getObject("event_id", UUID.class),
        rs.getObject("owner_user_id", UUID.class),
        rs.getObject("logical_pond_id", UUID.class),
        rs.getString("pond_name"),
        rs.getString("device_mac"),
        AlertSource.valueOf(rs.getString("alert_source")),
        AlertEventType.valueOf(rs.getString("event_type")),
        channelRaw == null ? null : SensorChannel.valueOf(channelRaw),
        AlertSeverity.valueOf(rs.getString("severity")),
        rs.getString("message"),
        toInstant(rs.getObject("event_occurred_at", OffsetDateTime.class)),
        toInstant(rs.getObject("triggered_at", OffsetDateTime.class)),
        rs.getBoolean("is_read"),
        toInstant(rs.getObject("read_at", OffsetDateTime.class)),
        rs.getString("correlation_id"));
  }

  private static DeliveryRecord mapDelivery(ResultSet rs, int rowNum) throws SQLException {
    return new DeliveryRecord(
        rs.getObject("id", UUID.class),
        rs.getObject("alert_id", UUID.class),
        NotifyChannel.valueOf(rs.getString("delivery_channel")),
        rs.getString("routing_key"),
        rs.getString("event_type"),
        rs.getObject("event_id", UUID.class),
        DeliveryStatus.valueOf(rs.getString("delivery_status")),
        rs.getInt("retry_count"),
        rs.getInt("max_retries"),
        toInstant(rs.getObject("next_retry_at", OffsetDateTime.class)),
        rs.getString("last_error"),
        toInstant(rs.getObject("sent_at", OffsetDateTime.class)),
        toInstant(rs.getObject("dlq_published_at", OffsetDateTime.class)),
        toInstant(rs.getObject("created_at", OffsetDateTime.class)),
        toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
  }

  private static OffsetDateTime toUtc(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static Instant toInstant(OffsetDateTime ts) {
    return ts == null ? null : ts.toInstant();
  }

  public record PendingAlertRow(
      UUID eventId,
      UUID pondId,
      String eventType,
      String routingKey,
      String payload,
      String correlationId,
      Instant eventOccurredAt,
      Instant receivedAt) {}

  public record IncidentState(
      String incidentKey,
      boolean active,
      Instant lastNotifiedAt,
      AlertSeverity lastSeverity,
      Instant lastEventOccurredAt,
      Instant nextReminderAt,
      int reminderCount,
      UUID pondId,
      SensorChannel channel,
      String deviceMac,
      Double lastValue,
      Double lastMin,
      Double lastMax,
      String lastCorrelationId) {

    public boolean hasRealEvent() {
      return lastCorrelationId != null
          || (lastEventOccurredAt != null && lastEventOccurredAt.isAfter(Instant.EPOCH));
    }
  }

  public record ClaimedDelivery(DeliveryRecord delivery, UUID leaseToken) {}

  public record DlqOutboxRow(
      UUID id,
      UUID deliveryId,
      String exchangeName,
      String routingKey,
      String correlationId,
      String payload,
      int retryCount) {}
}
