package com.aquacare.notification.application;

import com.aquacare.notification.domain.AlertEventType;
import com.aquacare.notification.domain.AlertMessageFormatter;
import com.aquacare.notification.domain.AlertSource;
import com.aquacare.notification.domain.PondNotificationProjection;
import com.aquacare.notification.domain.ThresholdBreachedEvent;
import com.aquacare.notification.infrastructure.AlertRepository;
import com.aquacare.notification.infrastructure.NotificationProperties;
import com.aquacare.notification.infrastructure.ProjectionRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Repeats active {@code ThresholdBreached} notifications every 30 minutes (V-38) until {@code
 * ThresholdRecovered} arrives or the pond is deleted (r5121719708).
 */
@Component
public class AlertReminderScheduler {

  private static final Logger LOG = LoggerFactory.getLogger(AlertReminderScheduler.class);
  private static final int MAX_REMINDERS_PER_TICK = 50;

  private final AlertRepository alertRepository;
  private final ProjectionRepository projectionRepository;
  private final AlertConsumerService alertConsumerService;
  private final TransactionTemplate transactionTemplate;
  private final NotificationProperties.Dedup dedupConfig;
  private final Duration reminderInterval;
  private final Clock clock;

  public AlertReminderScheduler(
      AlertRepository alertRepository,
      ProjectionRepository projectionRepository,
      AlertConsumerService alertConsumerService,
      TransactionTemplate transactionTemplate,
      NotificationProperties properties,
      Clock clock) {
    this.alertRepository = alertRepository;
    this.projectionRepository = projectionRepository;
    this.alertConsumerService = alertConsumerService;
    this.transactionTemplate = transactionTemplate;
    this.dedupConfig = properties.dedup();
    this.reminderInterval = dedupConfig.reminderInterval();
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${aquacare.dedup.reminder-check-delay-ms:1000}")
  public void emitDueReminders() {
    if (!dedupConfig.reminderEnabled() || reminderInterval.isZero()) {
      return;
    }
    try {
      transactionTemplate.executeWithoutResult(status -> processDueBatch());
    } catch (RuntimeException ex) {
      LOG.warn("Lỗi lập lịch nhắc lại cảnh báo: {}", ex.getMessage());
    }
  }

  private void processDueBatch() {
    Instant now = clock.instant();
    List<AlertRepository.IncidentState> due =
        alertRepository.lockDueReminders(now, MAX_REMINDERS_PER_TICK);
    for (AlertRepository.IncidentState incident : due) {
      if (incident.pondId() == null
          || incident.channel() == null
          || incident.lastValue() == null
          || incident.lastMin() == null
          || incident.lastMax() == null) {
        alertRepository.updateIncidentState(clearReminder(incident), now);
        continue;
      }
      Optional<PondNotificationProjection> maybePond =
          projectionRepository.findPond(incident.pondId());
      if (maybePond.isEmpty() || maybePond.get().deleted()) {
        alertRepository.updateIncidentState(clearReminder(incident), now);
        continue;
      }
      PondNotificationProjection pond = maybePond.get();
      int nextCount = incident.reminderCount() + 1;
      Instant nextReminderAt = now.plus(reminderInterval);
      // Preserve lastEventOccurredAt so an older ThresholdRecovered cannot cancel a newer breach,
      // and a valid newer ThresholdRecovered still cancels this reminder cleanly.
      alertRepository.updateIncidentState(
          new AlertRepository.IncidentState(
              incident.incidentKey(),
              true,
              now,
              incident.lastSeverity(),
              incident.lastEventOccurredAt(),
              nextReminderAt,
              nextCount,
              incident.pondId(),
              incident.channel(),
              incident.deviceMac(),
              incident.lastValue(),
              incident.lastMin(),
              incident.lastMax(),
              incident.lastCorrelationId()),
          now);

      String seed =
          incident.incidentKey()
              + ":"
              + incident.lastEventOccurredAt()
              + ":reminder:"
              + nextCount;
      UUID reminderEventId = UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));
      String correlationId =
          incident.lastCorrelationId() == null
              ? reminderEventId.toString()
              : incident.lastCorrelationId();
      String message =
          AlertMessageFormatter.formatBreachedReminder(
              nextCount,
              pond.pondName(),
              incident.channel(),
              incident.lastValue(),
              incident.lastMin(),
              incident.lastMax(),
              incident.lastSeverity(),
              incident.lastEventOccurredAt());
      alertConsumerService.persistAlertAndDeliveries(
          reminderEventId,
          pond,
          null,
          AlertSource.THRESHOLD,
          AlertEventType.ThresholdBreached,
          incident.channel(),
          incident.lastSeverity(),
          message,
          incident.lastEventOccurredAt(),
          now,
          correlationId,
          ThresholdBreachedEvent.ROUTING_KEY,
          pond.channelsFor(incident.channel()));
      LOG.info(
          "Đã phát nhắc lại lần {} cho sự cố kéo dài {}", nextCount, incident.incidentKey());
    }
  }

  private static AlertRepository.IncidentState clearReminder(
      AlertRepository.IncidentState incident) {
    return new AlertRepository.IncidentState(
        incident.incidentKey(),
        false,
        incident.lastNotifiedAt(),
        incident.lastSeverity(),
        incident.lastEventOccurredAt(),
        null,
        0,
        incident.pondId(),
        incident.channel(),
        incident.deviceMac(),
        incident.lastValue(),
        incident.lastMin(),
        incident.lastMax(),
        incident.lastCorrelationId());
  }
}
