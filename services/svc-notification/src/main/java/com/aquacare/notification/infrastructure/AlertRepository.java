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
 * JDBC repository for {@code alert_incident_states}, {@code alerts}, and {@code
 * notification_deliveries} inside {@code notification_schema}.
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

  private final JdbcTemplate jdbc;

  public AlertRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<IncidentState> lockIncidentState(String incidentKey) {
    List<IncidentState> rows =
        jdbc.query(
            "SELECT incident_key, active, last_notified_at, last_severity "
                + "FROM notification_schema.alert_incident_states "
                + "WHERE incident_key = ? FOR UPDATE",
            (rs, rowNum) ->
                new IncidentState(
                    rs.getString("incident_key"),
                    rs.getBoolean("active"),
                    toInstant(rs.getObject("last_notified_at", OffsetDateTime.class)),
                    AlertSeverity.valueOf(rs.getString("last_severity"))),
            incidentKey);
    return rows.stream().findFirst();
  }

  public void upsertIncidentState(
      String incidentKey, boolean active, Instant lastNotifiedAt, AlertSeverity severity,
      Instant now) {
    jdbc.update(
        "INSERT INTO notification_schema.alert_incident_states "
            + "(incident_key, active, last_notified_at, last_severity, updated_at) "
            + "VALUES (?, ?, ?, ?, ?) "
            + "ON CONFLICT (incident_key) DO UPDATE SET "
            + "active = EXCLUDED.active, "
            + "last_notified_at = EXCLUDED.last_notified_at, "
            + "last_severity = EXCLUDED.last_severity, "
            + "updated_at = EXCLUDED.updated_at",
        incidentKey,
        active,
        toUtc(lastNotifiedAt),
        severity.name(),
        toUtc(now));
  }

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

  public List<DeliveryRecord> lockDueDeliveries(
      boolean webPushOnly, Instant now, Instant leaseUntil, int limit) {
    String channelFilter =
        webPushOnly ? "d.delivery_channel = 'WEB_PUSH'" : "d.delivery_channel <> 'WEB_PUSH'";
    return jdbc.query(
        "WITH claimed AS ("
            + "SELECT d.id FROM notification_schema.notification_deliveries d "
            + "WHERE d.delivery_status IN ('PENDING', 'RETRYING') "
            + "AND "
            + channelFilter
            + " AND d.next_retry_at <= ? "
            + "ORDER BY d.next_retry_at ASC, d.created_at ASC "
            + "LIMIT ? "
            + "FOR UPDATE OF d SKIP LOCKED"
            + ") "
            + "UPDATE notification_schema.notification_deliveries d "
            + "SET next_retry_at = ?, updated_at = ? "
            + "FROM claimed "
            + "WHERE d.id = claimed.id "
            + "RETURNING "
            + DELIVERY_COLUMNS,
        AlertRepository::mapDelivery,
        toUtc(now),
        limit,
        toUtc(leaseUntil),
        toUtc(now));
  }

  public void markDeliverySent(UUID id, Instant sentAt) {
    jdbc.update(
        "UPDATE notification_schema.notification_deliveries "
            + "SET delivery_status = 'SENT', sent_at = ?, last_error = NULL, updated_at = ? "
            + "WHERE id = ?",
        toUtc(sentAt),
        toUtc(sentAt),
        id);
  }

  public void markDeliverySkipped(UUID id, String reason, Instant now) {
    jdbc.update(
        "UPDATE notification_schema.notification_deliveries "
            + "SET delivery_status = 'SKIPPED', last_error = ?, updated_at = ? "
            + "WHERE id = ?",
        new SqlParameterValue(Types.VARCHAR, reason),
        toUtc(now),
        id);
  }

  public void markDeliveryRetrying(
      UUID id, int retryCount, String error, Instant nextRetryAt, Instant now) {
    jdbc.update(
        "UPDATE notification_schema.notification_deliveries "
            + "SET delivery_status = 'RETRYING', retry_count = ?, last_error = ?, "
            + "next_retry_at = ?, updated_at = ? "
            + "WHERE id = ?",
        retryCount,
        new SqlParameterValue(Types.VARCHAR, error),
        toUtc(nextRetryAt),
        toUtc(now),
        id);
  }

  public void markDeliveryDlqFailed(
      UUID id, int retryCount, String error, Instant dlqPublishedAt, Instant now) {
    jdbc.update(
        "UPDATE notification_schema.notification_deliveries "
            + "SET delivery_status = 'DLQ_FAILED', retry_count = ?, last_error = ?, "
            + "dlq_published_at = ?, updated_at = ? "
            + "WHERE id = ?",
        retryCount,
        new SqlParameterValue(Types.VARCHAR, error),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(dlqPublishedAt)),
        toUtc(now),
        id);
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

  public record IncidentState(
      String incidentKey, boolean active, Instant lastNotifiedAt, AlertSeverity lastSeverity) {}
}
