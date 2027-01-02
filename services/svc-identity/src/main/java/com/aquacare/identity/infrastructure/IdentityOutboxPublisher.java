package com.aquacare.identity.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import com.aquacare.identity.domain.User;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Appends {@code UserContactUpdated} events to {@code identity_schema.outbox_events} within the
 * active transaction so {@code svc-notification} maintains a local contact projection (V-36,
 * QD-03-02).
 */
@Component
public class IdentityOutboxPublisher {

  public static final String AGGREGATE_TYPE_USER = "USER";
  public static final String ROUTING_USER_CONTACT_UPDATED = "identity.user-contact.updated";
  public static final String EVENT_USER_CONTACT_UPDATED = "UserContactUpdated";

  private static final Logger LOGGER = LoggerFactory.getLogger(IdentityOutboxPublisher.class);

  private final IdentityOutboxRepository outboxRepository;
  private final IdentityOutboxRelay outboxRelay;
  private final ObjectMapper objectMapper;

  public IdentityOutboxPublisher(
      IdentityOutboxRepository outboxRepository,
      IdentityOutboxRelay outboxRelay,
      ObjectMapper objectMapper) {
    this.outboxRepository = outboxRepository;
    this.outboxRelay = outboxRelay;
    this.objectMapper = objectMapper;
  }

  /** Appends {@code UserContactUpdated} for a newly created or updated user in the active TX. */
  public void appendUserContactUpdated(User user, Instant occurredAt) {
    appendUserContactSnapshot(user, occurredAt, occurredAt);
    LOGGER.info("Queued UserContactUpdated for userId={}", user.getId());
    scheduleRelayAfterCommit();
  }

  /**
   * Appends a {@code UserContactUpdated} snapshot without triggering the relay; caller must invoke
   * {@link #triggerRelayAfterCommit()} once after batching snapshots.
   */
  public void appendUserContactSnapshot(User user, Instant occurredAt, Instant enqueueAt) {
    UUID eventId = UUID.randomUUID();
    String correlationId = CorrelationIdContext.current().orElseGet(eventId::toString);
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("eventId", eventId.toString());
    payload.put("eventType", EVENT_USER_CONTACT_UPDATED);
    payload.put("occurredAt", occurredAt.toString());
    payload.put("correlationId", correlationId);
    payload.put("userId", user.getId().toString());
    payload.put("fullName", user.getFullName());
    payload.put("email", user.getEmail());

    IdentityOutboxEvent event =
        new IdentityOutboxEvent(
            eventId,
            null,
            AGGREGATE_TYPE_USER,
            user.getId().toString(),
            EVENT_USER_CONTACT_UPDATED,
            ROUTING_USER_CONTACT_UPDATED,
            correlationId,
            serializeJson(payload),
            IdentityOutboxEvent.STATUS_PENDING,
            0,
            null,
            enqueueAt,
            enqueueAt,
            null);
    outboxRepository.insert(event);
  }

  public void triggerRelayAfterCommit() {
    scheduleRelayAfterCommit();
  }

  private void scheduleRelayAfterCommit() {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              outboxRelay.triggerAsync();
            }
          });
    } else {
      outboxRelay.triggerAsync();
    }
  }

  private String serializeJson(Map<String, Object> payload) {
    try {
      return objectMapper.writeValueAsString(payload);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Failed to serialize identity outbox payload", ex);
    }
  }
}
