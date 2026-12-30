package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.domain.SensorChannel;
import com.aquacare.iotdevice.domain.TelemetryLog;
import com.aquacare.iotdevice.domain.TelemetryPoint;
import com.aquacare.iotdevice.domain.TelemetryRecord;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.StringJoiner;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Repository;

/** Bảng iot_device_schema.telemetry_logs (OOP-3, OOP-38). */
@Repository
public class TelemetryLogRepository {

  private static final RowMapper<TelemetryLog> LOG_MAPPER =
      (rs, rowNum) ->
          new TelemetryLog(
              rs.getLong("id"),
              rs.getString("device_mac"),
              rs.getObject("logical_pond_id", UUID.class),
              SensorChannel.valueOf(rs.getString("channel_code")),
              rs.getObject("measured_value", Double.class),
              rs.getString("fault_code"),
              rs.getBoolean("is_offline_synced"),
              rs.getString("idempotency_key"),
              rs.getObject("recorded_at", OffsetDateTime.class),
              rs.getObject("ingested_at", OffsetDateTime.class));

  private static final RowMapper<TelemetryPoint> RAW_POINT_MAPPER =
      (rs, rowNum) ->
          new TelemetryPoint(
              rs.getObject("recorded_at", OffsetDateTime.class).toInstant(),
              rs.getObject("measured_value", Double.class),
              rs.getBoolean("is_offline_synced"),
              rs.getString("fault_code"));

  private static final RowMapper<TelemetryPoint> DOWNSAMPLED_POINT_MAPPER =
      (rs, rowNum) ->
          new TelemetryPoint(
              rs.getObject("bucket_at", OffsetDateTime.class).toInstant(),
              rs.getObject("avg_value", Double.class),
              rs.getBoolean("any_offline_synced"),
              rs.getString("latest_fault_code"));

  private final JdbcTemplate jdbc;

  public TelemetryLogRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Lưu mỗi kênh thành một dòng trong một câu lệnh. Dòng trùng idempotency_key bị bỏ qua, không báo
   * lỗi. Kênh có mã lỗi được ghi {@code measured_value = NULL} cùng {@code fault_code}.
   *
   * @return chỉ các dòng mới để không phát lại kênh trùng
   */
  public List<TelemetryLog> insertIgnoringDuplicates(
      String mac, UUID pondId, TelemetryRecord record) {
    EnumSet<SensorChannel> channels = record.channels();
    if (channels.isEmpty()) {
      return List.of();
    }
    StringJoiner rows = new StringJoiner(", ");
    List<Object> args = new ArrayList<>();
    OffsetDateTime recordedAt = record.recordedAt().atOffset(ZoneOffset.UTC);
    for (SensorChannel channel : channels) {
      String faultCode = record.faults().get(channel.name());
      Double measuredValue = faultCode == null ? record.readings().get(channel) : null;
      if (faultCode == null && measuredValue == null) {
        continue;
      }
      rows.add("(?, ?, ?, ?, ?, false, ?, ?)");
      args.add(mac);
      args.add(pondId);
      args.add(channel.name());
      args.add(new SqlParameterValue(Types.DOUBLE, measuredValue));
      args.add(new SqlParameterValue(Types.VARCHAR, faultCode));
      args.add(record.idempotencyKey(mac, channel));
      args.add(recordedAt);
    }
    if (rows.length() == 0) {
      return List.of();
    }
    String sql =
        "INSERT INTO iot_device_schema.telemetry_logs (device_mac, logical_pond_id, channel_code,"
            + " measured_value, fault_code, is_offline_synced, idempotency_key, recorded_at)"
            + " VALUES "
            + rows
            + " ON CONFLICT (idempotency_key) DO NOTHING RETURNING *";
    return jdbc.query(sql, LOG_MAPPER, args.toArray());
  }

  /**
   * Lưu các mẫu đồng bộ bù với {@code is_offline_synced = true} và giữ đúng {@code recorded_at}.
   * Khử trùng theo cả khóa offline {@code (MAC, seq, recordedAt, channel)} lẫn khóa live {@code
   * (MAC, seq, channel)} ở cùng {@code recorded_at}.
   *
   * @return danh sách các dòng mới được ghi thành công vào CSDL
   */
  public List<TelemetryLog> insertOfflineBatchIgnoringDuplicates(
      String mac, UUID pondId, List<TelemetryRecord> records) {
    if (records == null || records.isEmpty()) {
      return List.of();
    }
    String sql =
        "INSERT INTO iot_device_schema.telemetry_logs (device_mac, logical_pond_id, channel_code,"
            + " measured_value, fault_code, is_offline_synced, idempotency_key, recorded_at)"
            + " SELECT ?, ?, ?, ?, ?, true, ?, ?"
            + " WHERE NOT EXISTS ("
            + "   SELECT 1 FROM iot_device_schema.telemetry_logs existing"
            + "   WHERE existing.device_mac = ?"
            + "     AND existing.channel_code = ?"
            + "     AND existing.recorded_at = ?"
            + "     AND (existing.idempotency_key = ? OR existing.idempotency_key = ?)"
            + " )"
            + " ON CONFLICT (idempotency_key) DO NOTHING RETURNING *";

    List<TelemetryLog> insertedAll = new ArrayList<>();
    for (TelemetryRecord record : records) {
      EnumSet<SensorChannel> channels = record.channels();
      OffsetDateTime recordedAt = record.recordedAt().atOffset(ZoneOffset.UTC);
      for (SensorChannel channel : channels) {
        String faultCode = record.faults().get(channel.name());
        Double measuredValue = faultCode == null ? record.readings().get(channel) : null;
        if (faultCode == null && measuredValue == null) {
          continue;
        }
        String offlineKey = record.offlineIdempotencyKey(mac, channel);
        String liveKey = record.idempotencyKey(mac, channel);
        List<TelemetryLog> rows =
            jdbc.query(
                sql,
                LOG_MAPPER,
                mac,
                pondId,
                channel.name(),
                new SqlParameterValue(Types.DOUBLE, measuredValue),
                new SqlParameterValue(Types.VARCHAR, faultCode),
                offlineKey,
                recordedAt,
                mac,
                channel.name(),
                recordedAt,
                offlineKey,
                liveKey);
        insertedAll.addAll(rows);
      }
    }
    return insertedAll;
  }

  /** Đếm số mẫu nhưng dừng ở {@code limit} để tránh quét toàn bộ khoảng thời gian lớn. */
  public long countUpToLimit(
      UUID pondId, SensorChannel channel, Instant from, Instant to, int limit) {
    String sql =
        "SELECT COUNT(*) FROM ("
            + "SELECT 1 FROM iot_device_schema.telemetry_logs"
            + " WHERE logical_pond_id = ? AND channel_code = ?"
            + " AND recorded_at >= ? AND recorded_at <= ?"
            + " LIMIT ?"
            + ") sub";
    Long count =
        jdbc.queryForObject(
            sql, Long.class, pondId, channel.name(), utc(from), utc(to), limit);
    return count == null ? 0L : count;
  }

  /** Trả mẫu thô trong khoảng đóng {@code [from, to]} theo thứ tự thời gian tăng dần. */
  public List<TelemetryPoint> findRaw(
      UUID pondId, SensorChannel channel, Instant from, Instant to) {
    String sql =
        "SELECT recorded_at, measured_value, is_offline_synced, fault_code"
            + " FROM iot_device_schema.telemetry_logs"
            + " WHERE logical_pond_id = ? AND channel_code = ?"
            + " AND recorded_at >= ? AND recorded_at <= ?"
            + " ORDER BY recorded_at ASC";
    return jdbc.query(sql, RAW_POINT_MAPPER, pondId, channel.name(), utc(from), utc(to));
  }

  /**
   * Gộp mẫu theo bucket thời gian cố định trong khoảng đóng {@code [from, to]}. Giá trị là trung
   * bình các mẫu không lỗi; {@code isOfflineSynced} là OR của bucket và {@code faultCode} là mã lỗi
   * mới nhất.
   */
  public List<TelemetryPoint> findDownsampled(
      UUID pondId,
      SensorChannel channel,
      Instant from,
      Instant to,
      long bucketSeconds) {
    String sql =
        "SELECT to_timestamp(floor(extract(epoch FROM recorded_at) / ?) * ?) AS bucket_at,"
            + " AVG(measured_value) FILTER (WHERE fault_code IS NULL) AS avg_value,"
            + " BOOL_OR(is_offline_synced) AS any_offline_synced,"
            + " (ARRAY_AGG(fault_code ORDER BY recorded_at DESC)"
            + " FILTER (WHERE fault_code IS NOT NULL))[1] AS latest_fault_code"
            + " FROM iot_device_schema.telemetry_logs"
            + " WHERE logical_pond_id = ? AND channel_code = ?"
            + " AND recorded_at >= ? AND recorded_at <= ?"
            + " GROUP BY bucket_at"
            + " ORDER BY bucket_at ASC";
    return jdbc.query(
        sql,
        DOWNSAMPLED_POINT_MAPPER,
        bucketSeconds,
        bucketSeconds,
        pondId,
        channel.name(),
        utc(from),
        utc(to));
  }

  private static OffsetDateTime utc(Instant instant) {
    return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }
}
