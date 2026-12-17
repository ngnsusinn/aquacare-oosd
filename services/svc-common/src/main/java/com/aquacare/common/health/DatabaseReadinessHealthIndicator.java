package com.aquacare.common.health;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * Database readiness health indicator used by Actuator's /health/ready group. Executes a lightweight
 * query against the service's own DataSource and emits a clear ERROR log with active correlationId
 * whenever the database cannot be reached.
 */
public class DatabaseReadinessHealthIndicator implements HealthIndicator {

  private static final Logger LOGGER =
      LoggerFactory.getLogger(DatabaseReadinessHealthIndicator.class);
  private static final String VALIDATION_QUERY = "SELECT 1";
  private static final int QUERY_TIMEOUT_SECONDS = 2;

  private final DataSource dataSource;

  public DatabaseReadinessHealthIndicator(final DataSource dataSource) {
    this.dataSource = dataSource;
  }

  @Override
  public Health health() {
    try (Connection connection = dataSource.getConnection();
        PreparedStatement statement = connection.prepareStatement(VALIDATION_QUERY)) {
      statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
      try (ResultSet resultSet = statement.executeQuery()) {
        if (resultSet.next()) {
          return Health.up().build();
        }
      }
      LOGGER.error("Database readiness check returned empty result for validation query");
      return Health.down().build();
    } catch (Exception ex) {
      LOGGER.error(
          "Database readiness check failed: {} - {}",
          ex.getClass().getSimpleName(),
          rootCauseSummary(ex));
      return Health.down().build();
    }
  }

  private String rootCauseSummary(final Throwable throwable) {
    Throwable current = throwable;
    while (current.getCause() != null && current.getCause() != current) {
      current = current.getCause();
    }
    final String message = current.getMessage();
    if (message == null || message.isBlank()) {
      return current.getClass().getSimpleName();
    }
    return message.replaceAll("[\\r\\n]+", " ").trim();
  }
}
