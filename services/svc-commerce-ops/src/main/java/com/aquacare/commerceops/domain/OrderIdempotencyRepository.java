package com.aquacare.commerceops.domain;

import java.util.Optional;
import java.util.UUID;

/**
 * Persistence port for idempotent order creation and cancellation (V-46).
 */
public interface OrderIdempotencyRepository {

  void lockOperationKey(UUID idempotencyKey, UUID actorUserId, String operation);

  Optional<IdempotencyRecord> find(UUID idempotencyKey, UUID actorUserId, String operation);

  void save(
      UUID idempotencyKey,
      UUID actorUserId,
      String operation,
      String requestHash,
      UUID orderId,
      int responseStatus);

  /**
   * Recorded idempotency entry for a previously committed order mutation.
   */
  record IdempotencyRecord(String requestHash, UUID orderId, int responseStatus) {}
}
