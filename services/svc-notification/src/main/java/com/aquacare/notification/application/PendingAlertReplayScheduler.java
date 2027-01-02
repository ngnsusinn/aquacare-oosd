package com.aquacare.notification.application;

import com.aquacare.notification.domain.DeviceOfflineEvent;
import com.aquacare.notification.domain.ThresholdBreachedEvent;
import com.aquacare.notification.domain.ThresholdRecoveredEvent;
import com.aquacare.notification.infrastructure.AlertRepository;
import com.aquacare.notification.infrastructure.NotificationProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Replays parked {@code pending_alert_events} in chronological order once their {@code
 * pond_notification_projection} arrives, deduplicating via {@code eventId} (r5121719705).
 */
@Component
public class PendingAlertReplayScheduler {

  private static final Logger LOG = LoggerFactory.getLogger(PendingAlertReplayScheduler.class);

  private final AlertRepository alertRepository;
  private final AlertConsumerService alertConsumerService;
  private final ObjectMapper objectMapper;
  private final TransactionTemplate transactionTemplate;
  private final NotificationProperties.PendingReplay config;

  public PendingAlertReplayScheduler(
      AlertRepository alertRepository,
      AlertConsumerService alertConsumerService,
      ObjectMapper objectMapper,
      TransactionTemplate transactionTemplate,
      NotificationProperties properties) {
    this.alertRepository = alertRepository;
    this.alertConsumerService = alertConsumerService;
    this.objectMapper = objectMapper;
    this.transactionTemplate = transactionTemplate;
    this.config = properties.pendingReplay();
  }

  @Scheduled(fixedDelayString = "${aquacare.pending-replay.poll-delay-ms:1000}")
  public void replayAllReady() {
    if (!config.enabled()) {
      return;
    }
    try {
      replayForPond(null);
    } catch (RuntimeException ex) {
      LOG.warn("Lỗi xử lý lại sự kiện chờ bản sao ao: {}", ex.getMessage());
    }
  }

  public void replayForPond(UUID pondId) {
    if (!config.enabled()) {
      return;
    }
    List<UUID> readyIds = alertRepository.findReadyPendingEventIds(pondId, config.batchSize());
    for (UUID eventId : readyIds) {
      transactionTemplate.executeWithoutResult(status -> replayOne(eventId));
    }
  }

  private void replayOne(UUID eventId) {
    Optional<AlertRepository.PendingAlertRow> maybeRow = alertRepository.lockPendingEvent(eventId);
    if (maybeRow.isEmpty()) {
      return;
    }
    AlertRepository.PendingAlertRow row = maybeRow.get();
    try {
      JsonNode root = objectMapper.readTree(row.payload());
      switch (row.eventType()) {
        case ThresholdBreachedEvent.EVENT_TYPE ->
            alertConsumerService.handleThresholdBreached(ThresholdBreachedEvent.from(root));
        case ThresholdRecoveredEvent.EVENT_TYPE ->
            alertConsumerService.handleThresholdRecovered(ThresholdRecoveredEvent.from(root));
        case DeviceOfflineEvent.EVENT_TYPE ->
            alertConsumerService.handleDeviceOffline(DeviceOfflineEvent.from(root));
        default -> {
          LOG.warn("Xóa sự kiện chờ có eventType không hỗ trợ: {}", row.eventType());
          alertRepository.deletePendingEvent(eventId);
          return;
        }
      }
      alertRepository.deletePendingEvent(eventId);
      LOG.info(
          "Đã xử lý lại sự kiện chờ eventId={} type={} pondId={}",
          eventId,
          row.eventType(),
          row.pondId());
    } catch (IOException | IllegalArgumentException ex) {
      LOG.warn(
          "Xóa sự kiện chờ hỏng payload eventId={} type={}: {}",
          eventId,
          row.eventType(),
          ex.getMessage());
      alertRepository.deletePendingEvent(eventId);
    }
  }
}
