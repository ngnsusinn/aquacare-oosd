package com.aquacare.notification.application;

import com.aquacare.notification.domain.AlertEventType;
import com.aquacare.notification.domain.AlertMessageFormatter;
import com.aquacare.notification.domain.AlertRecord;
import com.aquacare.notification.domain.AlertSeverity;
import com.aquacare.notification.domain.AlertSeverityCalculator;
import com.aquacare.notification.domain.AlertSource;
import com.aquacare.notification.domain.DedupPolicy;
import com.aquacare.notification.domain.DeliveryRecord;
import com.aquacare.notification.domain.DeliveryStatus;
import com.aquacare.notification.domain.DeviceOfflineEvent;
import com.aquacare.notification.domain.NotifyChannel;
import com.aquacare.notification.domain.PondNotificationProjection;
import com.aquacare.notification.domain.SensorChannel;
import com.aquacare.notification.domain.ThresholdBreachedEvent;
import com.aquacare.notification.domain.ThresholdRecoveredEvent;
import com.aquacare.notification.infrastructure.AlertRepository;
import com.aquacare.notification.infrastructure.NotificationProperties;
import com.aquacare.notification.infrastructure.ProcessedEventRepository;
import com.aquacare.notification.infrastructure.ProjectionRepository;
import com.aquacare.notification.infrastructure.TelegramLinkRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Consumes alert domain events ({@code ThresholdBreached}, {@code ThresholdRecovered}, {@code
 * DeviceOffline}), enforces idempotency by {@code eventId}, applies 30-minute incident cooldown,
 * persists history, and schedules per-channel delivery rows without evaluating thresholds
 * (FR-MON-002, NFR-REL-004, V-36, V-38, V-42).
 */
@Service
public class AlertConsumerService {

  private static final Logger LOG = LoggerFactory.getLogger(AlertConsumerService.class);

  private final ProcessedEventRepository processedEventRepository;
  private final ProjectionRepository projectionRepository;
  private final TelegramLinkRepository telegramLinkRepository;
  private final AlertRepository alertRepository;
  private final DeliveryDispatcher deliveryDispatcher;
  private final NotificationProperties properties;
  private final DedupPolicy dedupPolicy;
  private final Clock clock;

  public AlertConsumerService(
      ProcessedEventRepository processedEventRepository,
      ProjectionRepository projectionRepository,
      TelegramLinkRepository telegramLinkRepository,
      AlertRepository alertRepository,
      DeliveryDispatcher deliveryDispatcher,
      NotificationProperties properties,
      Clock clock) {
    this.processedEventRepository = processedEventRepository;
    this.projectionRepository = projectionRepository;
    this.telegramLinkRepository = telegramLinkRepository;
    this.alertRepository = alertRepository;
    this.deliveryDispatcher = deliveryDispatcher;
    this.properties = properties;
    this.dedupPolicy = new DedupPolicy(Duration.ofMinutes(properties.dedup().cooldownMinutes()));
    this.clock = clock;
  }

  @Transactional
  public void handleThresholdBreached(ThresholdBreachedEvent event) {
    Instant now = clock.instant();
    if (!processedEventRepository.markProcessedIfNew(
        event.eventId(), event.eventType(), ThresholdBreachedEvent.ROUTING_KEY, now)) {
      LOG.info("Bỏ qua sự kiện ThresholdBreached trùng eventId={}", event.eventId());
      return;
    }
    PondNotificationProjection pond = requireActivePond(event.pondId(), event.eventType());
    if (pond == null) {
      return;
    }
    String incidentKey = DedupPolicy.thresholdIncidentKey(event.pondId(), event.channel());
    if (isSuppressedByCooldown(incidentKey, now)) {
      LOG.info("Chống gửi lặp trong cửa sổ cooldown cho incidentKey={}", incidentKey);
      return;
    }

    AlertSeverity severity =
        AlertSeverityCalculator.forThresholdBreach(event.value(), event.min(), event.max());
    String message =
        AlertMessageFormatter.formatBreached(
            pond.pondName(), event.channel(), event.value(), event.min(), event.max(), severity);
    alertRepository.upsertIncidentState(incidentKey, true, now, severity, now);

    persistAlertAndDeliveries(
        event.eventId(),
        pond,
        null,
        AlertSource.THRESHOLD,
        AlertEventType.ThresholdBreached,
        event.channel(),
        severity,
        message,
        event.occurredAt(),
        now,
        event.correlationId(),
        ThresholdBreachedEvent.ROUTING_KEY,
        pond.channelsFor(event.channel()));
  }

  @Transactional
  public void handleThresholdRecovered(ThresholdRecoveredEvent event) {
    Instant now = clock.instant();
    if (!processedEventRepository.markProcessedIfNew(
        event.eventId(), event.eventType(), ThresholdRecoveredEvent.ROUTING_KEY, now)) {
      LOG.info("Bỏ qua sự kiện ThresholdRecovered trùng eventId={}", event.eventId());
      return;
    }
    PondNotificationProjection pond = requireActivePond(event.pondId(), event.eventType());
    if (pond == null) {
      return;
    }
    String incidentKey = DedupPolicy.thresholdIncidentKey(event.pondId(), event.channel());
    // Clear active incident state so a subsequent breach notifies immediately (FR-MON-002).
    alertRepository.lockIncidentState(incidentKey);
    alertRepository.upsertIncidentState(incidentKey, false, now, AlertSeverity.INFO, now);

    String message =
        AlertMessageFormatter.formatRecovered(pond.pondName(), event.channel(), event.value());
    persistAlertAndDeliveries(
        event.eventId(),
        pond,
        null,
        AlertSource.THRESHOLD,
        AlertEventType.ThresholdRecovered,
        event.channel(),
        AlertSeverity.INFO,
        message,
        event.occurredAt(),
        now,
        event.correlationId(),
        ThresholdRecoveredEvent.ROUTING_KEY,
        pond.channelsFor(event.channel()));
  }

  @Transactional
  public void handleDeviceOffline(DeviceOfflineEvent event) {
    Instant now = clock.instant();
    if (!processedEventRepository.markProcessedIfNew(
        event.eventId(), event.eventType(), DeviceOfflineEvent.ROUTING_KEY, now)) {
      LOG.info("Bỏ qua sự kiện DeviceOffline trùng eventId={}", event.eventId());
      return;
    }
    if (event.pondId() == null) {
      LOG.info("Bỏ qua DeviceOffline chưa gắn ao deviceMac={}", event.deviceMac());
      return;
    }
    PondNotificationProjection pond = requireActivePond(event.pondId(), event.eventType());
    if (pond == null) {
      return;
    }
    String incidentKey = DedupPolicy.offlineIncidentKey(event.deviceMac());
    if (isSuppressedByCooldown(incidentKey, now)) {
      LOG.info("Chống gửi lặp DeviceOffline trong cửa sổ cooldown cho {}", incidentKey);
      return;
    }
    alertRepository.upsertIncidentState(incidentKey, true, now, AlertSeverity.CRITICAL, now);

    String message =
        AlertMessageFormatter.formatDeviceOffline(
            pond.pondName(), event.deviceMac(), event.lastHeartbeatAt());
    persistAlertAndDeliveries(
        event.eventId(),
        pond,
        event.deviceMac(),
        AlertSource.OFFLINE,
        AlertEventType.DeviceOffline,
        null,
        AlertSeverity.CRITICAL,
        message,
        event.occurredAt(),
        now,
        event.correlationId(),
        DeviceOfflineEvent.ROUTING_KEY,
        pond.unionAllChannels());
  }

  private PondNotificationProjection requireActivePond(UUID pondId, String eventType) {
    PondNotificationProjection pond =
        projectionRepository
            .findPond(pondId)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "Chưa có bản sao pond_notification_projection cho pondId="
                            + pondId
                            + " khi nhận "
                            + eventType));
    if (pond.deleted()) {
      LOG.info("Bỏ qua sự kiện {} vì ao pondId={} đã bị xóa", eventType, pondId);
      return null;
    }
    return pond;
  }

  private boolean isSuppressedByCooldown(String incidentKey, Instant now) {
    Optional<AlertRepository.IncidentState> existing =
        alertRepository.lockIncidentState(incidentKey);
    return existing
        .map(state -> dedupPolicy.shouldSuppress(state.active(), state.lastNotifiedAt(), now))
        .orElse(false);
  }

  private void persistAlertAndDeliveries(
      UUID eventId,
      PondNotificationProjection pond,
      String deviceMac,
      AlertSource source,
      AlertEventType eventType,
      SensorChannel channel,
      AlertSeverity severity,
      String message,
      Instant eventOccurredAt,
      Instant now,
      String correlationId,
      String routingKey,
      List<NotifyChannel> targetChannels) {
    AlertRecord alert =
        new AlertRecord(
            UUID.randomUUID(),
            eventId,
            pond.ownerUserId(),
            pond.pondId(),
            pond.pondName(),
            deviceMac,
            source,
            eventType,
            channel,
            severity,
            message,
            eventOccurredAt,
            now,
            false,
            null,
            correlationId);
    alertRepository.insertAlert(alert);

    if (targetChannels.isEmpty()) {
      LOG.info(
          "Lưu cảnh báo alertId={} nhưng không gửi tin vì người dùng tắt hết kênh", alert.id());
      return;
    }

    boolean hasWebPush = false;
    boolean hasExternal = false;
    boolean hasTelegramLink =
        targetChannels.contains(NotifyChannel.MESSAGING)
            && telegramLinkRepository.findByUserId(pond.ownerUserId()).isPresent();

    for (NotifyChannel notifyChannel : targetChannels) {
      boolean skipTelegram = notifyChannel == NotifyChannel.MESSAGING && !hasTelegramLink;
      DeliveryRecord delivery =
          new DeliveryRecord(
              UUID.randomUUID(),
              alert.id(),
              notifyChannel,
              routingKey,
              eventType.name(),
              eventId,
              skipTelegram ? DeliveryStatus.SKIPPED : DeliveryStatus.PENDING,
              0,
              properties.delivery().maxRetries(),
              now,
              skipTelegram ? "TELEGRAM_NOT_LINKED" : null,
              null,
              null,
              now,
              now);
      alertRepository.insertDelivery(delivery);
      if (!skipTelegram) {
        if (notifyChannel == NotifyChannel.WEB_PUSH) {
          hasWebPush = true;
        } else {
          hasExternal = true;
        }
      }
    }

    boolean dispatchWs = hasWebPush;
    boolean dispatchExternal = hasExternal;
    if (dispatchWs || dispatchExternal) {
      triggerAfterCommit(dispatchWs, dispatchExternal);
    }
  }

  private void triggerAfterCommit(boolean dispatchWs, boolean dispatchExternal) {
    Runnable trigger =
        () -> {
          if (dispatchWs) {
            deliveryDispatcher.triggerWebPushAsync();
          }
          if (dispatchExternal) {
            deliveryDispatcher.triggerExternalAsync();
          }
        };
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              trigger.run();
            }
          });
    } else {
      trigger.run();
    }
  }
}
