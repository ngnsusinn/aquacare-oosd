package com.aquacare.pondconfig.infrastructure;

import com.aquacare.pondconfig.domain.Pond;
import com.aquacare.pondconfig.domain.PondRepository;
import com.aquacare.pondconfig.domain.SensorChannelConfig;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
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
 * Emits a one-time outbox backfill of pond owner, name, and per-channel {@code notifyChannels}
 * into {@code svc-notification} for ponds created before OOP-84 (V-36, QD-03-02).
 */
@Component
@ConditionalOnProperty(
    prefix = "aquacare.notification-sync",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
public class NotificationPondProjectionBackfill {

  public static final String SYNC_NAME = "notification_pond_projection_v1";

  private static final Logger LOGGER =
      LoggerFactory.getLogger(NotificationPondProjectionBackfill.class);
  private static final Comparator<Pond> POND_ORDER =
      Comparator.comparing(Pond::getCreatedAt).thenComparing(Pond::getId);

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactionTemplate;
  private final AmqpAdmin amqpAdmin;
  private final PondRepository pondRepository;
  private final SensorChannelConfigRepository sensorConfigRepository;
  private final OutboxPublisher outboxPublisher;
  private final String pondQueue;
  private final AtomicBoolean completed = new AtomicBoolean(false);
  private final AtomicBoolean waitingLogged = new AtomicBoolean(false);

  public NotificationPondProjectionBackfill(
      JdbcTemplate jdbc,
      TransactionTemplate transactionTemplate,
      AmqpAdmin amqpAdmin,
      PondRepository pondRepository,
      SensorChannelConfigRepository sensorConfigRepository,
      OutboxPublisher outboxPublisher,
      @Value(
              "${aquacare.notification-sync.pond-queue:"
                  + "svc-notification.pond.notification-profile.updated}")
          String pondQueue) {
    this.jdbc = jdbc;
    this.transactionTemplate = transactionTemplate;
    this.amqpAdmin = amqpAdmin;
    this.pondRepository = pondRepository;
    this.sensorConfigRepository = sensorConfigRepository;
    this.outboxPublisher = outboxPublisher;
    this.pondQueue = pondQueue;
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
      LOGGER.warn("Legacy notification pond backfill attempt failed: {}", ex.getMessage());
    }
  }

  private boolean isAlreadyCompleted() {
    List<Boolean> done =
        jdbc.query(
            "SELECT completed_at IS NOT NULL FROM pond_config_schema.projection_sync_state"
                + " WHERE sync_name = ?",
            (rs, rowNum) -> rs.getBoolean(1),
            SYNC_NAME);
    return !done.isEmpty() && Boolean.TRUE.equals(done.getFirst());
  }

  private boolean consumerQueueReady() {
    try {
      if (amqpAdmin.getQueueProperties(pondQueue) != null) {
        waitingLogged.set(false);
        return true;
      }
      if (waitingLogged.compareAndSet(false, true)) {
        LOGGER.info(
            "Waiting for consumer queue ({}) before backfilling legacy pond notification profiles",
            pondQueue);
      }
      return false;
    } catch (AmqpException ex) {
      if (waitingLogged.compareAndSet(false, true)) {
        LOGGER.info(
            "RabbitMQ unavailable while checking {} for notification backfill: {}",
            pondQueue,
            ex.getMessage());
      }
      return false;
    }
  }

  private boolean runLockedBackfill() {
    List<String> locked =
        jdbc.query(
            "SELECT sync_name FROM pond_config_schema.projection_sync_state"
                + " WHERE sync_name = ? AND completed_at IS NULL FOR UPDATE SKIP LOCKED",
            (rs, rowNum) -> rs.getString(1),
            SYNC_NAME);
    if (locked.isEmpty()) {
      return isAlreadyCompleted();
    }

    Instant now = Instant.now();
    List<Pond> ponds = pondRepository.findAll().stream().sorted(POND_ORDER).toList();
    Map<UUID, List<SensorChannelConfig>> sensorsByPond =
        sensorConfigRepository.findAll().stream()
            .collect(Collectors.groupingBy(SensorChannelConfig::getPondId));

    int count = 0;
    for (Pond pond : ponds) {
      List<SensorChannelConfig> sensors = sensorsByPond.getOrDefault(pond.getId(), List.of());
      Instant snapshotAt = latestUpdate(pond, sensors, now);
      outboxPublisher.appendPondNotificationProfileSnapshot(pond, sensors, snapshotAt, now);
      count++;
    }

    jdbc.update(
        "UPDATE pond_config_schema.projection_sync_state SET completed_at = ?"
            + " WHERE sync_name = ?",
        OffsetDateTime.ofInstant(now, ZoneOffset.UTC),
        SYNC_NAME);
    if (count > 0) {
      outboxPublisher.triggerRelayAfterCommit();
    }
    LOGGER.info(
        "Completed legacy backfill {}: queued {} PondNotificationProfileUpdated snapshot(s)",
        SYNC_NAME,
        count);
    return true;
  }

  private static Instant latestUpdate(
      Pond pond, List<SensorChannelConfig> sensors, Instant now) {
    Instant latest = pond.getUpdatedAt();
    for (SensorChannelConfig sensor : sensors) {
      if (sensor.getUpdatedAt().isAfter(latest)) {
        latest = sensor.getUpdatedAt();
      }
    }
    return latest.isAfter(now) ? now : latest;
  }
}
