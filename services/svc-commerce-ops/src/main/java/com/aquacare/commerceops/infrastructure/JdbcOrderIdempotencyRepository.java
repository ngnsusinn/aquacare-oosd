package com.aquacare.commerceops.infrastructure;

import com.aquacare.commerceops.domain.OrderIdempotencyRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * PostgreSQL JDBC repository for {@code commerce_ops_schema.order_idempotency_keys}.
 */
@Repository
public class JdbcOrderIdempotencyRepository implements OrderIdempotencyRepository {

  private final JdbcTemplate jdbcTemplate;

  public JdbcOrderIdempotencyRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  @Override
  public void lockOperationKey(UUID idempotencyKey, UUID actorUserId, String operation) {
    String lockKey = operation + ":" + actorUserId + ":" + idempotencyKey;
    jdbcTemplate.queryForObject(
        "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class, lockKey);
  }

  @Override
  public Optional<IdempotencyRecord> find(UUID idempotencyKey, UUID actorUserId, String operation) {
    String sql =
        "SELECT request_hash, order_id, response_status "
            + "FROM commerce_ops_schema.order_idempotency_keys "
            + "WHERE idempotency_key = ? AND actor_user_id = ? AND operation = ?";
    List<IdempotencyRecord> rows =
        jdbcTemplate.query(
            sql,
            (rs, rowNum) ->
                new IdempotencyRecord(
                    rs.getString("request_hash"),
                    rs.getObject("order_id", UUID.class),
                    rs.getInt("response_status")),
            idempotencyKey,
            actorUserId,
            operation);
    return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
  }

  @Override
  public void save(
      UUID idempotencyKey,
      UUID actorUserId,
      String operation,
      String requestHash,
      UUID orderId,
      int responseStatus) {
    String sql =
        "INSERT INTO commerce_ops_schema.order_idempotency_keys ("
            + "idempotency_key, actor_user_id, operation, request_hash, order_id, response_status"
            + ") VALUES (?, ?, ?, ?, ?, ?)";
    jdbcTemplate.update(
        sql, idempotencyKey, actorUserId, operation, requestHash, orderId, responseStatus);
  }
}
