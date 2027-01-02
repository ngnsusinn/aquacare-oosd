package com.aquacare.identity.infrastructure;

import com.aquacare.identity.domain.User;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Emits a one-time outbox backfill of existing user accounts into {@code svc-notification} once its
 * consumer queue is declared on RabbitMQ (V-36, QD-03-02).
 */
@Component
@ConditionalOnProperty(
    prefix = "aquacare.notification-sync",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
public class UserContactProjectionBackfill {

  public static final String SYNC_NAME = "notification_user_projection_v1";

  private static final Logger LOGGER = LoggerFactory.getLogger(UserContactProjectionBackfill.class);
  private static final Comparator<User> USER_ORDER =
      Comparator.comparing(User::getCreatedAt).thenComparing(User::getId);

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactionTemplate;
  private final AmqpAdmin amqpAdmin;
  private final UserRepository userRepository;
  private final IdentityOutboxPublisher outboxPublisher;
  private final String userQueue;
  private final AtomicBoolean completed = new AtomicBoolean(false);
  private final AtomicBoolean waitingLogged = new AtomicBoolean(false);

  public UserContactProjectionBackfill(
      JdbcTemplate jdbc,
      TransactionTemplate transactionTemplate,
      AmqpAdmin amqpAdmin,
      UserRepository userRepository,
      IdentityOutboxPublisher outboxPublisher,
      @Value(
              "${aquacare.notification-sync.user-queue:"
                  + "svc-notification.identity.user-contact.updated}")
          String userQueue) {
    this.jdbc = jdbc;
    this.transactionTemplate = transactionTemplate;
    this.amqpAdmin = amqpAdmin;
    this.userRepository = userRepository;
    this.outboxPublisher = outboxPublisher;
    this.userQueue = userQueue;
  }

  @Scheduled(
      initialDelayString = "${aquacare.notification-sync.initial-delay-ms:0}",
      fixedDelayString = "${aquacare.notification-sync.poll-delay-ms:5000}")
  public void syncOnceIfPending() {
    if (completed.get()) {
      return;
    }
    try {
      if (isAlreadyCompleted()) {
        completed.set(true);
        return;
      }
      if (!consumerQueueReady()) {
        return;
      }
      Boolean finished = transactionTemplate.execute(status -> runLockedBackfill());
      if (Boolean.TRUE.equals(finished)) {
        completed.set(true);
      }
    } catch (RuntimeException ex) {
      LOGGER.warn("Legacy user contact backfill attempt failed: {}", ex.getMessage());
    }
  }

  private boolean isAlreadyCompleted() {
    List<Boolean> done =
        jdbc.query(
            "SELECT completed_at IS NOT NULL FROM identity_schema.projection_sync_state"
                + " WHERE sync_name = ?",
            (rs, rowNum) -> rs.getBoolean(1),
            SYNC_NAME);
    return !done.isEmpty() && Boolean.TRUE.equals(done.getFirst());
  }

  private boolean consumerQueueReady() {
    try {
      if (amqpAdmin.getQueueProperties(userQueue) != null) {
        waitingLogged.set(false);
        return true;
      }
      if (waitingLogged.compareAndSet(false, true)) {
        LOGGER.info(
            "Waiting for consumer queue ({}) before backfilling legacy user contacts", userQueue);
      }
      return false;
    } catch (AmqpException ex) {
      if (waitingLogged.compareAndSet(false, true)) {
        LOGGER.info(
            "RabbitMQ unavailable while checking {} for user contact backfill: {}",
            userQueue,
            ex.getMessage());
      }
      return false;
    }
  }

  private boolean runLockedBackfill() {
    List<String> locked =
        jdbc.query(
            "SELECT sync_name FROM identity_schema.projection_sync_state"
                + " WHERE sync_name = ? AND completed_at IS NULL FOR UPDATE SKIP LOCKED",
            (rs, rowNum) -> rs.getString(1),
            SYNC_NAME);
    if (locked.isEmpty()) {
      return isAlreadyCompleted();
    }

    Instant now = Instant.now();
    List<User> users = userRepository.findAll().stream().sorted(USER_ORDER).toList();
    int count = 0;
    for (User user : users) {
      Instant snapshotAt = user.getUpdatedAt().isAfter(now) ? now : user.getUpdatedAt();
      outboxPublisher.appendUserContactSnapshot(user, snapshotAt, now);
      count++;
    }

    jdbc.update(
        "UPDATE identity_schema.projection_sync_state SET completed_at = ?"
            + " WHERE sync_name = ?",
        OffsetDateTime.ofInstant(now, ZoneOffset.UTC),
        SYNC_NAME);
    if (count > 0) {
      outboxPublisher.triggerRelayAfterCommit();
    }
    LOGGER.info(
        "Completed legacy backfill {}: queued {} UserContactUpdated snapshot(s)",
        SYNC_NAME,
        count);
    return true;
  }
}
