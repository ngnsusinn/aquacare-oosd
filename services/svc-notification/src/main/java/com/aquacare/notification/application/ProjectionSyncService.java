package com.aquacare.notification.application;

import com.aquacare.notification.domain.PondNotificationProfileUpdatedEvent;
import com.aquacare.notification.domain.UserContactUpdatedEvent;
import com.aquacare.notification.infrastructure.AlertRepository;
import com.aquacare.notification.infrastructure.ProcessedEventRepository;
import com.aquacare.notification.infrastructure.ProjectionRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Synchronizes local pond and user contact projections inside {@code notification_schema}
 * idempotently by {@code eventId} (V-36, QD-03-02). Cancels active reminders when a pond is deleted
 * and triggers replay of parked alert events after commit (r5121719705, r5121719708).
 */
@Service
public class ProjectionSyncService {

  private static final Logger LOG = LoggerFactory.getLogger(ProjectionSyncService.class);

  private final ProcessedEventRepository processedEventRepository;
  private final ProjectionRepository projectionRepository;
  private final AlertRepository alertRepository;
  private final PendingAlertReplayScheduler pendingReplayScheduler;
  private final Clock clock;

  public ProjectionSyncService(
      ProcessedEventRepository processedEventRepository,
      ProjectionRepository projectionRepository,
      AlertRepository alertRepository,
      PendingAlertReplayScheduler pendingReplayScheduler,
      Clock clock) {
    this.processedEventRepository = processedEventRepository;
    this.projectionRepository = projectionRepository;
    this.alertRepository = alertRepository;
    this.pendingReplayScheduler = pendingReplayScheduler;
    this.clock = clock;
  }

  @Transactional
  public void handlePondProfileUpdated(PondNotificationProfileUpdatedEvent event) {
    Instant now = clock.instant();
    if (!processedEventRepository.markProcessedIfNew(
        event.eventId(),
        event.eventType(),
        PondNotificationProfileUpdatedEvent.ROUTING_KEY,
        now)) {
      LOG.debug("Ignored duplicate PondNotificationProfileUpdated eventId={}", event.eventId());
      return;
    }
    projectionRepository.upsertPondProfile(
        event.pondId(),
        event.ownerUserId(),
        event.pondName(),
        event.notifyChannelsByChannel(),
        event.deleted(),
        event.occurredAt(),
        now);
    if (event.deleted()) {
      alertRepository.cancelRemindersForPond(event.pondId(), now);
    }
    LOG.info(
        "Synced pond notification projection pondId={} ownerUserId={} deleted={}",
        event.pondId(),
        event.ownerUserId(),
        event.deleted());
    scheduleReplayAfterCommit(event.pondId());
  }

  @Transactional
  public void handleUserContactUpdated(UserContactUpdatedEvent event) {
    Instant now = clock.instant();
    if (!processedEventRepository.markProcessedIfNew(
        event.eventId(), event.eventType(), UserContactUpdatedEvent.ROUTING_KEY, now)) {
      LOG.debug("Ignored duplicate UserContactUpdated eventId={}", event.eventId());
      return;
    }
    projectionRepository.upsertUserContact(
        event.userId(), event.fullName(), event.email(), event.occurredAt(), now);
    LOG.info("Synced user contact projection userId={}", event.userId());
  }

  private void scheduleReplayAfterCommit(UUID pondId) {
    Runnable replay = () -> pendingReplayScheduler.replayForPond(pondId);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              replay.run();
            }
          });
    } else {
      replay.run();
    }
  }
}
