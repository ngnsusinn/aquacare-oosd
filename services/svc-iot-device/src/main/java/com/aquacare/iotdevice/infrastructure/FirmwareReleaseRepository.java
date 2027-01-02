package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.domain.FirmwareRelease;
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
 * Kho lưu trữ gói firmware đã ký trên bảng {@code iot_device_schema.firmware_releases} (OOP-57,
 * SRS B.2, FR-DEV-003).
 */
@Repository
public class FirmwareReleaseRepository {

  private static final String COLUMNS =
      "id, version_tag, target_mcu, release_notes, binary_url, sha256_checksum, size_bytes, "
          + "signature_algo, is_published, published_by, created_at";

  private static final RowMapper<FirmwareRelease> ROW_MAPPER = FirmwareReleaseRepository::mapRow;

  private final JdbcTemplate jdbc;

  public FirmwareReleaseRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void insert(FirmwareRelease release) {
    jdbc.update(
        "INSERT INTO iot_device_schema.firmware_releases ("
            + COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        new SqlParameterValue(Types.OTHER, release.id()),
        release.versionTag(),
        release.targetMcu().name(),
        release.releaseNotes(),
        release.binaryUrl(),
        release.sha256Checksum(),
        release.sizeBytes(),
        release.signatureAlgo(),
        release.published(),
        new SqlParameterValue(Types.OTHER, release.publishedBy()),
        new SqlParameterValue(Types.TIMESTAMP_WITH_TIMEZONE, toUtc(release.createdAt())));
  }

  public List<FirmwareRelease> findPublished(TargetMcu targetMcu) {
    if (targetMcu == null) {
      return jdbc.query(
          "SELECT "
              + COLUMNS
              + " FROM iot_device_schema.firmware_releases "
              + "WHERE is_published = TRUE ORDER BY created_at DESC",
          ROW_MAPPER);
    }
    return jdbc.query(
        "SELECT "
            + COLUMNS
            + " FROM iot_device_schema.firmware_releases "
            + "WHERE is_published = TRUE AND target_mcu = ? ORDER BY created_at DESC",
        ROW_MAPPER,
        targetMcu.name());
  }

  public Optional<FirmwareRelease> findPublishedById(UUID releaseId) {
    List<FirmwareRelease> rows =
        jdbc.query(
            "SELECT "
                + COLUMNS
                + " FROM iot_device_schema.firmware_releases "
                + "WHERE id = ? AND is_published = TRUE",
            ROW_MAPPER,
            new SqlParameterValue(Types.OTHER, releaseId));
    return rows.stream().findFirst();
  }

  public boolean existsByVersionAndTarget(String versionTag, TargetMcu targetMcu) {
    Boolean exists =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM iot_device_schema.firmware_releases "
                + "WHERE version_tag = ? AND target_mcu = ?)",
            Boolean.class,
            versionTag,
            targetMcu.name());
    return Boolean.TRUE.equals(exists);
  }

  private static FirmwareRelease mapRow(ResultSet rs, int rowNum) throws SQLException {
    return new FirmwareRelease(
        rs.getObject("id", UUID.class),
        rs.getString("version_tag"),
        TargetMcu.valueOf(rs.getString("target_mcu")),
        rs.getString("release_notes"),
        rs.getString("binary_url"),
        rs.getString("sha256_checksum").trim(),
        rs.getLong("size_bytes"),
        rs.getString("signature_algo"),
        rs.getBoolean("is_published"),
        rs.getObject("published_by", UUID.class),
        toInstant(rs.getObject("created_at", OffsetDateTime.class)));
  }

  private static OffsetDateTime toUtc(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static Instant toInstant(OffsetDateTime timestamp) {
    return timestamp == null ? null : timestamp.toInstant();
  }
}
