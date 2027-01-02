package com.aquacare.commerceops.infrastructure;

import com.aquacare.commerceops.domain.HardwarePackage;
import com.aquacare.commerceops.domain.PackageRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * PostgreSQL JDBC repository for {@code commerce_ops_schema.hardware_packages}.
 */
@Repository
public class JdbcPackageRepository implements PackageRepository {

  private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};

  private static final String SELECT_COLUMNS =
      "SELECT id, package_code, name, description, specs::text AS specs_json, "
          + "warranty_months, unit_price, stock_qty, is_active "
          + "FROM commerce_ops_schema.hardware_packages ";

  private final JdbcTemplate jdbcTemplate;
  private final ObjectMapper objectMapper;

  public JdbcPackageRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
    this.jdbcTemplate = jdbcTemplate;
    this.objectMapper = objectMapper;
  }

  @Override
  public List<HardwarePackage> findAllActive() {
    String sql = SELECT_COLUMNS + "WHERE is_active = TRUE ORDER BY package_code ASC, id ASC";
    return jdbcTemplate.query(sql, (rs, rowNum) -> mapRow(rs));
  }

  @Override
  public Optional<HardwarePackage> findActiveById(UUID packageId) {
    String sql = SELECT_COLUMNS + "WHERE id = ? AND is_active = TRUE";
    List<HardwarePackage> rows = jdbcTemplate.query(sql, (rs, rowNum) -> mapRow(rs), packageId);
    return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
  }

  @Override
  public Optional<HardwarePackage> findActiveByIdForUpdate(UUID packageId) {
    String sql = SELECT_COLUMNS + "WHERE id = ? AND is_active = TRUE FOR UPDATE";
    List<HardwarePackage> rows = jdbcTemplate.query(sql, (rs, rowNum) -> mapRow(rs), packageId);
    return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
  }

  @Override
  public boolean reserveStock(UUID packageId, int quantity, Instant updatedAt) {
    String sql =
        "UPDATE commerce_ops_schema.hardware_packages "
            + "SET stock_qty = stock_qty - ?, updated_at = ? "
            + "WHERE id = ? AND is_active = TRUE AND stock_qty >= ?";
    int updated =
        jdbcTemplate.update(sql, quantity, Timestamp.from(updatedAt), packageId, quantity);
    return updated == 1;
  }

  @Override
  public void releaseStock(UUID packageId, int quantity, Instant updatedAt) {
    String sql =
        "UPDATE commerce_ops_schema.hardware_packages "
            + "SET stock_qty = stock_qty + ?, updated_at = ? "
            + "WHERE id = ?";
    jdbcTemplate.update(sql, quantity, Timestamp.from(updatedAt), packageId);
  }

  private HardwarePackage mapRow(ResultSet rs) throws SQLException {
    String specsJson = rs.getString("specs_json");
    List<String> specs = parseSpecs(specsJson);
    return new HardwarePackage(
        rs.getObject("id", UUID.class),
        rs.getString("package_code"),
        rs.getString("name"),
        rs.getString("description"),
        specs,
        rs.getInt("warranty_months"),
        rs.getBigDecimal("unit_price"),
        rs.getInt("stock_qty"),
        rs.getBoolean("is_active"));
  }

  private List<String> parseSpecs(String specsJson) {
    if (specsJson == null || specsJson.isBlank()) {
      return List.of();
    }
    try {
      List<String> parsed = objectMapper.readValue(specsJson, STRING_LIST_TYPE);
      return parsed == null ? List.of() : parsed;
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Corrupted specs JSON in hardware_packages", ex);
    }
  }
}
