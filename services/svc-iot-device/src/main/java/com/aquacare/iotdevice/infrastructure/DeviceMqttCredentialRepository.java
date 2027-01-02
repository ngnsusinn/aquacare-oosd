package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.domain.DeviceMqttCredential;
import com.aquacare.iotdevice.domain.DeviceMqttCredentialStatus;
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
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Repository;

/**
 * Kho lưu trữ siêu dữ liệu tài khoản MQTT động trên bảng {@code
 * iot_device_schema.device_mqtt_credentials} (OOP-52).
 */
@Repository
public class DeviceMqttCredentialRepository {

  private static final String COLUMNS =
      "device_mac, mqtt_username, role_name, status, rotation_count, issued_at, issued_by, "
          + "reissued_at, reissued_by, first_connected_at, revoked_at, revoked_by, "
          + "created_at, updated_at";

  private static final String ADVISORY_LOCK_PREFIX = "device_mqtt_credentials:";

  private static final RowMapper<DeviceMqttCredential> ROW_MAPPER =
      DeviceMqttCredentialRepository::mapRow;

  private final JdbcTemplate jdbc;

  public DeviceMqttCredentialRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Giữ khóa giao dịch mức PostgreSQL theo từng MAC để tuần tự hóa các thao tác cấp/cấp lại/thu
   * hồi đồng thời ngay cả khi chưa tồn tại bản ghi.
   */
  public void acquireMacLock(String compactMac) {
    jdbc.query(
        "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
        rs -> null,
        ADVISORY_LOCK_PREFIX + compactMac);
  }

  public Optional<DeviceMqttCredential> findByMac(String compactMac) {
    List<DeviceMqttCredential> rows =
        jdbc.query(
            "SELECT "
                + COLUMNS
                + " FROM iot_device_schema.device_mqtt_credentials WHERE device_mac = ?",
            ROW_MAPPER,
            compactMac);
    return rows.stream().findFirst();
  }

  public DeviceMqttCredential insert(DeviceMqttCredential credential) {
    List<DeviceMqttCredential> rows =
        jdbc.query(
            "INSERT INTO iot_device_schema.device_mqtt_credentials ("
                + COLUMNS
                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING "
                + COLUMNS,
            ROW_MAPPER,
            credential.deviceMac(),
            credential.mqttUsername(),
            credential.roleName(),
            credential.status().name(),
            credential.rotationCount(),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(credential.issuedAt())),
            new SqlParameterValue(Types.OTHER, credential.issuedBy()),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(credential.reissuedAt())),
            new SqlParameterValue(Types.OTHER, credential.reissuedBy()),
            new SqlParameterValue(
                Types.TIMESTAMP_WITH_TIMEZONE, toUtc(credential.firstConnectedAt())),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(credential.revokedAt())),
            new SqlParameterValue(Types.OTHER, credential.revokedBy()),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(credential.createdAt())),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(credential.updatedAt())));
    if (rows.isEmpty()) {
      throw new IllegalStateException(
          "Không thể chèn bản ghi tài khoản MQTT cho MAC " + credential.deviceMac());
    }
    return rows.getFirst();
  }

  public DeviceMqttCredential updateOnReissue(String compactMac, UUID actorUserId, Instant now) {
    OffsetDateTime nowUtc = toUtc(now);
    List<DeviceMqttCredential> rows =
        jdbc.query(
            "UPDATE iot_device_schema.device_mqtt_credentials "
                + "SET status = 'ACTIVE', "
                + "    rotation_count = rotation_count + 1, "
                + "    reissued_at = ?, "
                + "    reissued_by = ?, "
                + "    revoked_at = NULL, "
                + "    revoked_by = NULL, "
                + "    updated_at = ? "
                + "WHERE device_mac = ? RETURNING "
                + COLUMNS,
            ROW_MAPPER,
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, nowUtc),
            new SqlParameterValue(Types.OTHER, actorUserId),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, nowUtc),
            compactMac);
    if (rows.isEmpty()) {
      throw new IllegalStateException(
          "Không tìm thấy bản ghi tài khoản MQTT để cấp lại cho MAC " + compactMac);
    }
    return rows.getFirst();
  }

  public DeviceMqttCredential updateOnRevoke(String compactMac, UUID actorUserId, Instant now) {
    OffsetDateTime nowUtc = toUtc(now);
    List<DeviceMqttCredential> rows =
        jdbc.query(
            "UPDATE iot_device_schema.device_mqtt_credentials "
                + "SET status = 'REVOKED', "
                + "    revoked_at = ?, "
                + "    revoked_by = ?, "
                + "    updated_at = ? "
                + "WHERE device_mac = ? RETURNING "
                + COLUMNS,
            ROW_MAPPER,
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, nowUtc),
            new SqlParameterValue(Types.OTHER, actorUserId),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, nowUtc),
            compactMac);
    if (rows.isEmpty()) {
      throw new IllegalStateException(
          "Không tìm thấy bản ghi tài khoản MQTT để thu hồi cho MAC " + compactMac);
    }
    return rows.getFirst();
  }

  /**
   * Đánh dấu nguyên tử thời điểm kết nối đầu tiên của thiết bị nếu tài khoản đang {@code ACTIVE}
   * và chưa từng ghi nhận {@code first_connected_at}.
   */
  public Optional<DeviceMqttCredential> markFirstConnectedIfNull(String compactMac, Instant now) {
    OffsetDateTime nowUtc = toUtc(now);
    List<DeviceMqttCredential> rows =
        jdbc.query(
            "UPDATE iot_device_schema.device_mqtt_credentials "
                + "SET first_connected_at = ?, "
                + "    updated_at = ? "
                + "WHERE device_mac = ? "
                + "  AND status = 'ACTIVE' "
                + "  AND first_connected_at IS NULL "
                + "RETURNING "
                + COLUMNS,
            ROW_MAPPER,
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, nowUtc),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, nowUtc),
            compactMac);
    return rows.stream().findFirst();
  }

  /**
   * Kiểm tra thiết bị đang ở trạng thái {@code ACTIVE} và đã được ghi nhận {@code
   * first_connected_at} trước đó hay chưa. Trả về {@code false} nếu chưa có tài khoản hoặc đang bị
   * thu hồi.
   */
  public boolean isFirstConnected(String compactMac) {
    List<Boolean> rows =
        jdbc.query(
            "SELECT (status = 'ACTIVE' AND first_connected_at IS NOT NULL) "
                + "FROM iot_device_schema.device_mqtt_credentials "
                + "WHERE device_mac = ?",
            (rs, rowNum) -> rs.getBoolean(1),
            compactMac);
    return rows.stream().findFirst().orElse(false);
  }

  private static DeviceMqttCredential mapRow(ResultSet rs, int rowNum) throws SQLException {
    return new DeviceMqttCredential(
        rs.getString("device_mac"),
        rs.getString("mqtt_username"),
        rs.getString("role_name"),
        DeviceMqttCredentialStatus.valueOf(rs.getString("status")),
        rs.getInt("rotation_count"),
        toInstant(rs.getObject("issued_at", OffsetDateTime.class)),
        rs.getObject("issued_by", UUID.class),
        toInstant(rs.getObject("reissued_at", OffsetDateTime.class)),
        rs.getObject("reissued_by", UUID.class),
        toInstant(rs.getObject("first_connected_at", OffsetDateTime.class)),
        toInstant(rs.getObject("revoked_at", OffsetDateTime.class)),
        rs.getObject("revoked_by", UUID.class),
        toInstant(rs.getObject("created_at", OffsetDateTime.class)),
        toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
  }

  private static OffsetDateTime toUtc(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static Instant toInstant(OffsetDateTime timestamp) {
    return timestamp == null ? null : timestamp.toInstant();
  }
}
