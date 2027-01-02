package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.domain.DeviceMac;
import com.aquacare.iotdevice.domain.DeviceRelayScheduleState;
import com.aquacare.iotdevice.domain.MaskSyncStatus;
import com.aquacare.iotdevice.domain.RelayCode;
import com.aquacare.iotdevice.domain.RelayScheduleChangedEvent;
import com.aquacare.iotdevice.domain.RelayScheduleEntry;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Repository;

/**
 * Kho lưu trữ bảng lịch rơ-le đang chờ/đã đồng bộ xuống bo mạch và hộp thư chờ sự kiện {@code
 * RelayScheduleChanged} (OOP-87).
 */
@Repository
public class DeviceRelayScheduleRepository {

  private static final TypeReference<List<RelayScheduleEntry>> LIST_TYPE =
      new TypeReference<>() {};

  private static final String COLUMNS =
      "device_mac, relay_code, logical_pond_id, schedules_json::text AS schedules_text, "
          + "sync_status, sync_command_id, schedule_updated_at, updated_at";

  private final JdbcTemplate jdbc;
  private final ObjectMapper json;

  public DeviceRelayScheduleRepository(JdbcTemplate jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  public Optional<DeviceRelayScheduleState> findByMacAndRelayForUpdate(
      String compactMac, RelayCode relayCode) {
    List<DeviceRelayScheduleState> rows =
        jdbc.query(
            "SELECT "
                + COLUMNS
                + " FROM iot_device_schema.device_relay_schedules "
                + "WHERE device_mac = ? AND relay_code = ? FOR UPDATE",
            (rs, rowNum) -> mapScheduleRow(rs),
            compactMac,
            relayCode.name());
    return rows.stream().findFirst();
  }

  public List<DeviceRelayScheduleState> findPendingByMacForUpdate(String compactMac) {
    return jdbc.query(
        "SELECT "
            + COLUMNS
            + " FROM iot_device_schema.device_relay_schedules "
            + "WHERE device_mac = ? AND sync_status = 'PENDING_SYNC' "
            + "ORDER BY relay_code ASC FOR UPDATE",
        (rs, rowNum) -> mapScheduleRow(rs),
        compactMac);
  }

  public List<DeviceRelayScheduleState> findAllByMacForUpdate(String compactMac) {
    return jdbc.query(
        "SELECT "
            + COLUMNS
            + " FROM iot_device_schema.device_relay_schedules "
            + "WHERE device_mac = ? ORDER BY relay_code ASC FOR UPDATE",
        (rs, rowNum) -> mapScheduleRow(rs),
        compactMac);
  }

  public DeviceRelayScheduleState upsertSchedule(
      String compactMac,
      RelayCode relayCode,
      UUID logicalPondId,
      List<RelayScheduleEntry> schedules,
      MaskSyncStatus syncStatus,
      String syncCommandId,
      Instant scheduleUpdatedAt,
      Instant now) {
    String encoded = encode(schedules);
    List<DeviceRelayScheduleState> rows =
        jdbc.query(
            "INSERT INTO iot_device_schema.device_relay_schedules "
                + "(device_mac, relay_code, logical_pond_id, schedules_json, sync_status, "
                + "sync_command_id, schedule_updated_at, updated_at) "
                + "VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?) "
                + "ON CONFLICT (device_mac, relay_code) DO UPDATE SET "
                + "logical_pond_id = EXCLUDED.logical_pond_id, "
                + "schedules_json = EXCLUDED.schedules_json, "
                + "sync_status = EXCLUDED.sync_status, "
                + "sync_command_id = EXCLUDED.sync_command_id, "
                + "schedule_updated_at = EXCLUDED.schedule_updated_at, "
                + "updated_at = EXCLUDED.updated_at "
                + "RETURNING "
                + COLUMNS,
            (rs, rowNum) -> mapScheduleRow(rs),
            compactMac,
            relayCode.name(),
            new SqlParameterValue(Types.OTHER, logicalPondId),
            encoded,
            syncStatus.name(),
            new SqlParameterValue(Types.VARCHAR, syncCommandId),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(scheduleUpdatedAt)),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(now)));
    return rows.getFirst();
  }

  public void markSyncedIfCommandMatches(
      String compactMac, RelayCode relayCode, String commandId, Instant now) {
    jdbc.update(
        "UPDATE iot_device_schema.device_relay_schedules "
            + "SET sync_status = 'SYNCED', updated_at = ? "
            + "WHERE device_mac = ? AND relay_code = ? AND sync_command_id = ?",
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(now)),
        compactMac,
        relayCode.name(),
        commandId);
  }

  public void savePendingScheduleEvent(RelayScheduleChangedEvent event, Instant receivedAt) {
    jdbc.update(
        "INSERT INTO iot_device_schema.pending_schedule_events "
            + "(event_id, logical_pond_id, device_mac, relay_code, schedules_json, "
            + "correlation_id, occurred_at, received_at) "
            + "VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?) ON CONFLICT (event_id) DO NOTHING",
        new SqlParameterValue(Types.OTHER, event.eventId()),
        new SqlParameterValue(Types.OTHER, event.pondId()),
        event.deviceMac().compact(),
        event.relay().name(),
        encode(event.schedules()),
        event.correlationId(),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(event.occurredAt())),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(receivedAt)));
  }

  public List<RelayScheduleChangedEvent> findPendingScheduleEventsForUpdate(
      String compactMac, UUID pondId) {
    return jdbc.query(
        "SELECT event_id, logical_pond_id, device_mac, relay_code, "
            + "schedules_json::text AS schedules_text, correlation_id, occurred_at "
            + "FROM iot_device_schema.pending_schedule_events "
            + "WHERE device_mac = ? AND logical_pond_id = ? "
            + "ORDER BY occurred_at ASC FOR UPDATE",
        (rs, rowNum) -> mapPendingRow(rs),
        compactMac,
        new SqlParameterValue(Types.OTHER, pondId));
  }

  public List<RelayScheduleChangedEvent> findObsoletePendingForOtherPondsForUpdate(
      String compactMac, UUID boundPondId, Instant boundAt) {
    return jdbc.query(
        "SELECT event_id, logical_pond_id, device_mac, relay_code, "
            + "schedules_json::text AS schedules_text, correlation_id, occurred_at "
            + "FROM iot_device_schema.pending_schedule_events "
            + "WHERE device_mac = ? AND logical_pond_id <> ? AND occurred_at <= ? "
            + "ORDER BY occurred_at ASC FOR UPDATE",
        (rs, rowNum) -> mapPendingRow(rs),
        compactMac,
        new SqlParameterValue(Types.OTHER, boundPondId),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(boundAt)));
  }

  public List<RelayScheduleChangedEvent> findObsoletePendingForUnboundForUpdate(
      String compactMac, UUID unboundPondId, Instant unboundAt) {
    return jdbc.query(
        "SELECT event_id, logical_pond_id, device_mac, relay_code, "
            + "schedules_json::text AS schedules_text, correlation_id, occurred_at "
            + "FROM iot_device_schema.pending_schedule_events "
            + "WHERE device_mac = ? AND logical_pond_id = ? AND occurred_at <= ? "
            + "ORDER BY occurred_at ASC FOR UPDATE",
        (rs, rowNum) -> mapPendingRow(rs),
        compactMac,
        new SqlParameterValue(Types.OTHER, unboundPondId),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(unboundAt)));
  }

  public void deletePendingScheduleEvent(UUID eventId) {
    jdbc.update(
        "DELETE FROM iot_device_schema.pending_schedule_events WHERE event_id = ?",
        new SqlParameterValue(Types.OTHER, eventId));
  }

  private DeviceRelayScheduleState mapScheduleRow(ResultSet rs) throws SQLException {
    return new DeviceRelayScheduleState(
        rs.getString("device_mac"),
        RelayCode.valueOf(rs.getString("relay_code")),
        rs.getObject("logical_pond_id", UUID.class),
        decode(rs.getString("schedules_text")),
        MaskSyncStatus.valueOf(rs.getString("sync_status")),
        rs.getString("sync_command_id"),
        toInstant(rs.getObject("schedule_updated_at", OffsetDateTime.class)),
        toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
  }

  private RelayScheduleChangedEvent mapPendingRow(ResultSet rs) throws SQLException {
    return new RelayScheduleChangedEvent(
        rs.getObject("event_id", UUID.class),
        RelayScheduleChangedEvent.EVENT_TYPE,
        toInstant(rs.getObject("occurred_at", OffsetDateTime.class)),
        rs.getString("correlation_id"),
        rs.getObject("logical_pond_id", UUID.class),
        DeviceMac.parseCompactFormat(rs.getString("device_mac")),
        RelayCode.valueOf(rs.getString("relay_code")),
        decode(rs.getString("schedules_text")));
  }

  private String encode(List<RelayScheduleEntry> schedules) {
    try {
      return json.writeValueAsString(schedules == null ? List.of() : schedules);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Không tuần tự hóa được lịch rơ-le", ex);
    }
  }

  private List<RelayScheduleEntry> decode(String raw) {
    if (raw == null || raw.isBlank()) {
      return List.of();
    }
    try {
      List<RelayScheduleEntry> parsed = json.readValue(raw, LIST_TYPE);
      return parsed == null ? List.of() : List.copyOf(parsed);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Dữ liệu schedules_json trong CSDL không hợp lệ", ex);
    }
  }

  private static OffsetDateTime toUtc(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static Instant toInstant(OffsetDateTime timestamp) {
    return timestamp == null ? null : timestamp.toInstant();
  }
}
