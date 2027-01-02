package com.aquacare.pondconfig.infrastructure;

import com.aquacare.pondconfig.application.RelayScheduleJson;
import com.aquacare.pondconfig.application.SensorConflictException;
import com.aquacare.pondconfig.domain.RelayCode;
import com.aquacare.pondconfig.domain.RelaySchedule;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Stores idempotency keys for {@code PUT /ponds/{pondId}/relay-schedules/{relay}} inside the same
 * transaction as the locked pond, actuator config, and outbox event.
 */
@Repository
public class RelayScheduleIdempotencyRepository {

  private final JdbcTemplate jdbc;
  private final ObjectMapper json;

  public RelayScheduleIdempotencyRepository(JdbcTemplate jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  /**
   * Returns {@code true} if this exact request was already committed, {@code false} if new, or
   * throws {@code 409 IDEMPOTENCY_KEY_REUSED} if the key was used with a different schedule list.
   */
  public boolean isMatchingReplay(
      UUID actorId, UUID pondId, RelayCode relay, UUID key, List<RelaySchedule> schedules) {
    String encoded = RelayScheduleJson.encode(json, schedules);
    List<Boolean> rows =
        jdbc.query(
            """
            SELECT request_body = CAST(? AS jsonb) AS matches
            FROM pond_config_schema.relay_schedule_put_results
            WHERE actor_id = ? AND pond_id = ? AND relay_code = ? AND request_key = ?
            """,
            (rs, rowNum) -> rs.getBoolean("matches"),
            encoded,
            actorId,
            pondId,
            relay.name(),
            key);
    if (rows.isEmpty()) {
      return false;
    }
    if (!Boolean.TRUE.equals(rows.get(0))) {
      throw new SensorConflictException(
          "IDEMPOTENCY_KEY_REUSED", "Idempotency-Key đã được dùng cho lịch hẹn giờ khác.");
    }
    return true;
  }

  public void save(
      UUID actorId, UUID pondId, RelayCode relay, UUID key, List<RelaySchedule> schedules) {
    String encoded = RelayScheduleJson.encode(json, schedules);
    jdbc.update(
        """
        INSERT INTO pond_config_schema.relay_schedule_put_results
          (actor_id, pond_id, relay_code, request_key, request_body)
        VALUES (?, ?, ?, ?, CAST(? AS jsonb))
        """,
        actorId,
        pondId,
        relay.name(),
        key,
        encoded);
  }
}
