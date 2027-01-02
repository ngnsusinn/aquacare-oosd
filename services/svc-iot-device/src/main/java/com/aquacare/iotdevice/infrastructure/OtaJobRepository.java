package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.domain.OtaJob;
import com.aquacare.iotdevice.domain.OtaJobStatus;
import com.aquacare.iotdevice.domain.TargetMcu;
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
 * Kho lưu trữ tác vụ cập nhật OTA trên bảng {@code iot_device_schema.ota_jobs} (OOP-57, SRS B.2,
 * FR-DEV-003).
 */
@Repository
public class OtaJobRepository {

  private static final String COLUMNS =
      "id, device_mac, logical_pond_id, release_id, command_id, target_mcu, version_tag, "
          + "job_status, progress_percent, error_code, detail, actor_user_id, correlation_id, "
          + "download_expires_at, expires_at, created_at, updated_at, completed_at";

  private static final String ACTIVE_STATUS_SQL =
      "('PENDING', 'DOWNLOADING', 'VERIFYING', 'FLASHING', 'REBOOTING')";

  private static final RowMapper<OtaJob> ROW_MAPPER = OtaJobRepository::mapRow;

  private final JdbcTemplate jdbc;

  public OtaJobRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void insert(OtaJob job) {
    jdbc.update(
        "INSERT INTO iot_device_schema.ota_jobs ("
            + COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        new SqlParameterValue(Types.OTHER, job.id()),
        job.deviceMac(),
        new SqlParameterValue(Types.OTHER, job.logicalPondId()),
        new SqlParameterValue(Types.OTHER, job.releaseId()),
        job.commandId(),
        job.targetMcu().name(),
        job.versionTag(),
        job.status().name(),
        job.progressPercent(),
        new SqlParameterValue(Types.VARCHAR, job.errorCode()),
        new SqlParameterValue(Types.VARCHAR, job.detail()),
        new SqlParameterValue(Types.OTHER, job.actorUserId()),
        job.correlationId(),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(job.downloadExpiresAt())),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(job.expiresAt())),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(job.createdAt())),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(job.updatedAt())),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(job.completedAt())));
  }

  public Optional<OtaJob> findById(UUID jobId) {
    List<OtaJob> rows =
        jdbc.query(
            "SELECT " + COLUMNS + " FROM iot_device_schema.ota_jobs WHERE id = ?",
            ROW_MAPPER,
            new SqlParameterValue(Types.OTHER, jobId));
    return rows.stream().findFirst();
  }

  public Optional<OtaJob> findByIdAndMac(UUID jobId, String compactMac) {
    List<OtaJob> rows =
        jdbc.query(
            "SELECT "
                + COLUMNS
                + " FROM iot_device_schema.ota_jobs WHERE id = ? AND device_mac = ?",
            ROW_MAPPER,
            new SqlParameterValue(Types.OTHER, jobId),
            compactMac);
    return rows.stream().findFirst();
  }

  public Optional<OtaJob> findByIdAndMacForUpdate(UUID jobId, String compactMac) {
    List<OtaJob> rows =
        jdbc.query(
            "SELECT "
                + COLUMNS
                + " FROM iot_device_schema.ota_jobs WHERE id = ? AND device_mac = ? FOR UPDATE",
            ROW_MAPPER,
            new SqlParameterValue(Types.OTHER, jobId),
            compactMac);
    return rows.stream().findFirst();
  }

  public boolean hasActiveJob(String compactMac) {
    Boolean exists =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM iot_device_schema.ota_jobs "
                + "WHERE device_mac = ? AND job_status IN "
                + ACTIVE_STATUS_SQL
                + ")",
            Boolean.class,
            compactMac);
    return Boolean.TRUE.equals(exists);
  }

  public OtaJob updateState(
      UUID jobId,
      OtaJobStatus status,
      int progressPercent,
      String errorCode,
      String detail,
      Instant updatedAt,
      Instant completedAt) {
    List<OtaJob> rows =
        jdbc.query(
            "UPDATE iot_device_schema.ota_jobs "
                + "SET job_status = ?, "
                + "    progress_percent = ?, "
                + "    error_code = ?, "
                + "    detail = ?, "
                + "    updated_at = ?, "
                + "    completed_at = ? "
                + "WHERE id = ? RETURNING "
                + COLUMNS,
            ROW_MAPPER,
            status.name(),
            progressPercent,
            new SqlParameterValue(Types.VARCHAR, errorCode),
            new SqlParameterValue(Types.VARCHAR, detail),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(updatedAt)),
            new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(completedAt)),
            new SqlParameterValue(Types.OTHER, jobId));
    if (rows.isEmpty()) {
      throw new IllegalStateException("Không tìm thấy OTA job " + jobId);
    }
    return rows.getFirst();
  }

  public Optional<OtaJob> markFailedIfActive(
      UUID jobId, String errorCode, String detail, Instant now) {
    OffsetDateTime nowUtc = toUtc(now);
    List<OtaJob> rows =
        jdbc.query(
            "UPDATE iot_device_schema.ota_jobs "
                + "SET job_status = 'FAILED', "
                + "    error_code = ?, "
                + "    detail = ?, "
                + "    updated_at = ?, "
                + "    completed_at = ? "
                + "WHERE id = ? AND job_status IN "
                + ACTIVE_STATUS_SQL
                + " RETURNING "
                + COLUMNS,
            ROW_MAPPER,
            errorCode,
            detail,
            nowUtc,
            nowUtc,
            new SqlParameterValue(Types.OTHER, jobId));
    return rows.stream().findFirst();
  }

  /**
   * Đánh dấu thất bại các tác vụ OTA quá hạn {@code expires_at <= now}.
   */
  public List<OtaJob> failExpiredJobs(Instant now, String errorCode, String detail) {
    OffsetDateTime nowUtc = toUtc(now);
    return jdbc.query(
        "UPDATE iot_device_schema.ota_jobs "
            + "SET job_status = 'FAILED', "
            + "    error_code = ?, "
            + "    detail = ?, "
            + "    updated_at = ?, "
            + "    completed_at = ? "
            + "WHERE job_status IN "
            + ACTIVE_STATUS_SQL
            + " AND expires_at <= ? "
            + "RETURNING "
            + COLUMNS,
        ROW_MAPPER,
        errorCode,
        detail,
        nowUtc,
        nowUtc,
        nowUtc);
  }

  /**
   * Chuyển các tác vụ OTA chưa sang bước {@code REBOOTING} sang {@code FAILED/DEVICE_OFFLINE} khi
   * mạch mất heartbeat quá 90 giây. Tác vụ đang {@code REBOOTING} tiếp tục chờ timeout tổng để
   * không đánh fail nhầm nếu mạch khởi động lại chậm trước khi báo {@code ROLLED_BACK}/{@code
   * SUCCEEDED}.
   */
  public List<OtaJob> failPreRebootJobsOnOffline(
      String compactMac, Instant now, String errorCode, String detail) {
    OffsetDateTime nowUtc = toUtc(now);
    return jdbc.query(
        "UPDATE iot_device_schema.ota_jobs "
            + "SET job_status = 'FAILED', "
            + "    error_code = ?, "
            + "    detail = ?, "
            + "    updated_at = ?, "
            + "    completed_at = ? "
            + "WHERE device_mac = ? "
            + "  AND job_status IN ('PENDING', 'DOWNLOADING', 'VERIFYING', 'FLASHING') "
            + "RETURNING "
            + COLUMNS,
        ROW_MAPPER,
        errorCode,
        detail,
        nowUtc,
        nowUtc,
        compactMac);
  }

  private static OtaJob mapRow(ResultSet rs, int rowNum) throws SQLException {
    return new OtaJob(
        rs.getObject("id", UUID.class),
        rs.getString("device_mac"),
        rs.getObject("logical_pond_id", UUID.class),
        rs.getObject("release_id", UUID.class),
        rs.getString("command_id"),
        TargetMcu.valueOf(rs.getString("target_mcu")),
        rs.getString("version_tag"),
        OtaJobStatus.valueOf(rs.getString("job_status")),
        rs.getInt("progress_percent"),
        rs.getString("error_code"),
        rs.getString("detail"),
        rs.getObject("actor_user_id", UUID.class),
        rs.getString("correlation_id"),
        toInstant(rs.getObject("download_expires_at", OffsetDateTime.class)),
        toInstant(rs.getObject("expires_at", OffsetDateTime.class)),
        toInstant(rs.getObject("created_at", OffsetDateTime.class)),
        toInstant(rs.getObject("updated_at", OffsetDateTime.class)),
        toInstant(rs.getObject("completed_at", OffsetDateTime.class)));
  }

  private static OffsetDateTime toUtc(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static Instant toInstant(OffsetDateTime timestamp) {
    return timestamp == null ? null : timestamp.toInstant();
  }
}
