package com.aquacare.pondconfig.infrastructure;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * JPA repository for transactional outbox records with SKIP LOCKED batch claiming.
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

  @Query(
      value =
          "SELECT * FROM pond_config_schema.outbox_events "
              + "WHERE status = 'PENDING' AND next_retry_at <= :now "
              + "ORDER BY sequence_no ASC "
              + "LIMIT :limit "
              + "FOR UPDATE SKIP LOCKED",
      nativeQuery = true)
  List<OutboxEvent> lockNextPendingBatch(
      @Param("now") OffsetDateTime now, @Param("limit") int limit);
}
