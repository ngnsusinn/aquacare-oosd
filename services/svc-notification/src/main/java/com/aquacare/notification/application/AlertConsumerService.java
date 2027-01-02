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
import com.aquacare.notification.domain.SensorMaskChangedEvent;
import com.aquacare.notification.domain.ThresholdBreachedEvent;
import com.aquacare.notification.domain.ThresholdRecoveredEvent;
import com.aquacare.notification.infrastructure.AlertRepository;
import com.aquacare.notification.infrastructure.NotificationProperties;
import com.aquacare.notification.infrastructure.ProcessedEventRepository;
import com.aquacare.notification.infrastructure.ProjectionRepository;
import com.aquacare.notification.infrastructure.TelegramLinkRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Consumes alert domain events ({@code ThresholdBreached}, {@code ThresholdRecovered}, {@code
 * DeviceOffline}), parks events whose pond projection has not arrived yet (r5121719705), guards
 * incident state monotonically by {@code occurredAt} (r5121719717), schedules repeating 30-minute
 * reminders cancelled on recovery (r5121719708), and triggers per-channel delivery lanes.
 */
@Service
public class AlertConsumerService {

  private static final Logger LOG = LoggerFactory.getLogger(AlertConsumerService.class);

  private final ProcessedEventRepository processedEventRepository;
  private final ProjectionRepository projectionRepository;
  private final TelegramLinkRepository telegramLinkRepository;
  private final AlertRepository alertRepository;
  private final DeliveryDispatcher deliveryDispatcher;
  private final ObjectMapper objectMapper;
  private final NotificationProperties properties;
  private final DedupPolicy dedupPolicy;
  private final Duration reminderInterval;
  private final Clock clock;

  public AlertConsumerService(
      ProcessedEventRepository processedEventRepository,
      ProjectionRepository projectionRepository,
      TelegramLinkRepository telegramLinkRepository,
      AlertRepository alertRepository,
      DeliveryDispatcher deliveryDispatcher,
      ObjectMapper objectMapper,
      NotificationProperties properties,
      Clock clock) {
    this.processedEventRepository = processedEventRepository;
    this.projectionRepository = projectionRepository;
    this.telegramLinkRepository = telegramLinkRepository;
    this.alertRepository = alertRepository;
    this.deliveryDispatcher = deliveryDispatcher;
    this.objectMapper = objectMapper;
    this.properties = properties;
    this.dedupPolicy = new DedupPolicy(properties.dedup().cooldownDuration());
    this.reminderInterval = properties.dedup().reminderInterval();
    this.clock = clock;
  }

  @Transactional
  public void handleThresholdBreached(ThresholdBreachedEvent event) {
    Instant now = clock.instant();
    Optional<PondNotificationProjection> maybePond = projectionRepository.findPond(event.pondId());
    if (maybePond.isEmpty()) {
      parkPendingEvent(
          event.eventId(),
          event.pondId(),
          event.eventType(),
          ThresholdBreachedEvent.ROUTING_KEY,
          event,
          event.correlationId(),
          event.occurredAt(),
          now);
      return;
    }
    if (!processedEventRepository.markProcessedIfNew(
        event.eventId(), event.eventType(), ThresholdBreachedEvent.ROUTING_KEY, now)) {
      LOG.info("Bỏ qua sự kiện ThresholdBreached trùng eventId={}", event.eventId());
      return;
    }
    PondNotificationProjection pond = maybePond.get();
    if (pond.deleted()) {
      LOG.info("Bỏ qua ThresholdBreached vì ao pondId={} đã bị xóa", event.pondId());
      return;
    }

    String incidentKey = DedupPolicy.thresholdIncidentKey(event.pondId(), event.channel());
    AlertRepository.IncidentState existing =
        alertRepository.ensureAndLockIncidentState(incidentKey, now);
    if (existing.hasRealEvent() && event.occurredAt().isBefore(existing.lastEventOccurredAt())) {
      LOG.info(
          "Bỏ qua ThresholdBreached cũ eventId={} occurredAt={} < state occurredAt={} ({})",
          event.eventId(),
          event.occurredAt(),
          existing.lastEventOccurredAt(),
          incidentKey);
      return;
    }

    AlertSeverity severity =
        AlertSeverityCalculator.forThresholdBreach(event.value(), event.min(), event.max());
    if (dedupPolicy.shouldSuppress(existing.active(), existing.lastNotifiedAt(), now)) {
      // Advance event metadata without resetting next_reminder_at or sending duplicate alerts.
      alertRepository.updateIncidentState(
          new AlertRepository.IncidentState(
              incidentKey,
              true,
              existing.lastNotifiedAt(),
              severity,
              event.occurredAt(),
              existing.nextReminderAt(),
              existing.reminderCount(),
              event.pondId(),
              event.channel(),
              null,
              event.value(),
              event.min(),
              event.max(),
              event.correlationId()),
          now);
      LOG.info("Chống gửi lặp trong cửa sổ cooldown cho incidentKey={}", incidentKey);
      return;
    }

    Instant nextReminderAt =
        properties.dedup().reminderEnabled() && !reminderInterval.isZero()
            ? now.plus(reminderInterval)
            : null;
    alertRepository.updateIncidentState(
        new AlertRepository.IncidentState(
            incidentKey,
            true,
            now,
            severity,
            event.occurredAt(),
            nextReminderAt,
            0,
            event.pondId(),
            event.channel(),
            null,
            event.value(),
            event.min(),
            event.max(),
            event.correlationId()),
        now);

    String message =
        AlertMessageFormatter.formatBreached(
            pond.pondName(),
            event.channel(),
            event.value(),
            event.min(),
            event.max(),
            severity,
            event.occurredAt());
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
    Optional<PondNotificationProjection> maybePond = projectionRepository.findPond(event.pondId());
    if (maybePond.isEmpty()) {
      parkPendingEvent(
          event.eventId(),
          event.pondId(),
          event.eventType(),
          ThresholdRecoveredEvent.ROUTING_KEY,
          event,
          event.correlationId(),
          event.occurredAt(),
          now);
      return;
    }
    if (!processedEventRepository.markProcessedIfNew(
        event.eventId(), event.eventType(), ThresholdRecoveredEvent.ROUTING_KEY, now)) {
      LOG.info("Bỏ qua sự kiện ThresholdRecovered trùng eventId={}", event.eventId());
      return;
    }
    PondNotificationProjection pond = maybePond.get();
    if (pond.deleted()) {
      LOG.info("Bỏ qua ThresholdRecovered vì ao pondId={} đã bị xóa", event.pondId());
      return;
    }

    String incidentKey = DedupPolicy.thresholdIncidentKey(event.pondId(), event.channel());
    AlertRepository.IncidentState existing =
        alertRepository.ensureAndLockIncidentState(incidentKey, now);
    if (existing.hasRealEvent() && event.occurredAt().isBefore(existing.lastEventOccurredAt())) {
      LOG.info(
          "Bỏ qua ThresholdRecovered cũ eventId={} occurredAt={} < state occurredAt={} ({})",
          event.eventId(),
          event.occurredAt(),
          existing.lastEventOccurredAt(),
          incidentKey);
      return;
    }

    // Clear active incident state and cancel any scheduled 30-minute reminder.
    alertRepository.updateIncidentState(
        new AlertRepository.IncidentState(
            incidentKey,
            false,
            now,
            AlertSeverity.INFO,
            event.occurredAt(),
            null,
            0,
            event.pondId(),
            event.channel(),
            null,
            event.value(),
            null,
            null,
            event.correlationId()),
        now);

    String message =
        AlertMessageFormatter.formatRecovered(
            pond.pondName(), event.channel(), event.value(), event.occurredAt());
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
  public void handleSensorMaskChanged(SensorMaskChangedEvent event) {
    Instant now = clock.instant();
    if (!processedEventRepository.markProcessedIfNew(
        event.eventId(), event.eventType(), SensorMaskChangedEvent.ROUTING_KEY, now)) {
      LOG.info("Bỏ qua sự kiện SensorMaskChanged trùng eventId={}", event.eventId());
      return;
    }
    if (event.samplingEnabled()) {
      LOG.info(
          "Bỏ qua SensorMaskChanged bật lại kênh pondId={} channel={}",
          event.pondId(),
          event.channel());
      return;
    }
    String incidentKey = DedupPolicy.thresholdIncidentKey(event.pondId(), event.channel());
    AlertRepository.IncidentState existing =
        alertRepository.ensureAndLockIncidentState(incidentKey, now);
    if (existing.hasRealEvent() && event.occurredAt().isBefore(existing.lastEventOccurredAt())) {
      LOG.info(
          "Bỏ qua SensorMaskChanged cũ eventId={} occurredAt={} < state occurredAt={} ({})",
          event.eventId(),
          event.occurredAt(),
          existing.lastEventOccurredAt(),
          incidentKey);
      return;
    }
    // Cancel active 30-minute reminders when a sensor channel is disabled (r5122816262), because
    // svc-iot-device resets breach_state without emitting ThresholdRecovered.
    alertRepository.updateIncidentState(
        new AlertRepository.IncidentState(
            incidentKey,
            false,
            existing.lastNotifiedAt(),
            existing.lastSeverity(),
            event.occurredAt(),
            null,
            0,
            event.pondId(),
            event.channel(),
            event.deviceMac(),
            existing.lastValue(),
            existing.lastMin(),
            existing.lastMax(),
            event.correlationId()),
        now);
    LOG.info(
        "Đã hủy nhắc lại cho kênh bị vô hiệu hóa pondId={} channel={} ({})",
        event.pondId(),
        event.channel(),
        incidentKey);
  }

  @Transactional
  public void handleDeviceOffline(DeviceOfflineEvent event) {
    Instant now = clock.instant();
    if (event.pondId() == null) {
      if (processedEventRepository.markProcessedIfNew(
          event.eventId(), event.eventType(), DeviceOfflineEvent.ROUTING_KEY, now)) {
        LOG.info("Bỏ qua DeviceOffline chưa gắn ao deviceMac={}", event.deviceMac());
      }
      return;
    }
    Optional<PondNotificationProjection> maybePond = projectionRepository.findPond(event.pondId());
    if (maybePond.isEmpty()) {
      parkPendingEvent(
          event.eventId(),
          event.pondId(),
          event.eventType(),
          DeviceOfflineEvent.ROUTING_KEY,
          event,
          event.correlationId(),
          event.occurredAt(),
          now);
      return;
    }
    if (!processedEventRepository.markProcessedIfNew(
        event.eventId(), event.eventType(), DeviceOfflineEvent.ROUTING_KEY, now)) {
      LOG.info("Bỏ qua sự kiện DeviceOffline trùng eventId={}", event.eventId());
      return;
    }
    PondNotificationProjection pond = maybePond.get();
    if (pond.deleted()) {
      LOG.info("Bỏ qua DeviceOffline vì ao pondId={} đã bị xóa", event.pondId());
      return;
    }

    String incidentKey = DedupPolicy.offlineIncidentKey(event.deviceMac());
    AlertRepository.IncidentState existing =
        alertRepository.ensureAndLockIncidentState(incidentKey, now);
    if (existing.hasRealEvent() && event.occurredAt().isBefore(existing.lastEventOccurredAt())) {
      LOG.info(
          "Bỏ qua DeviceOffline cũ eventId={} occurredAt={} < state occurredAt={} ({})",
          event.eventId(),
          event.occurredAt(),
          existing.lastEventOccurredAt(),
          incidentKey);
      return;
    }
    if (dedupPolicy.shouldSuppress(existing.active(), existing.lastNotifiedAt(), now)) {
      alertRepository.updateIncidentState(
          new AlertRepository.IncidentState(
              incidentKey,
              true,
              existing.lastNotifiedAt(),
              AlertSeverity.CRITICAL,
              event.occurredAt(),
              null,
              0,
              pond.pondId(),
              null,
              event.deviceMac(),
              null,
              null,
              null,
              event.correlationId()),
          now);
      LOG.info("Chống gửi lặp DeviceOffline trong cửa sổ cooldown cho {}", incidentKey);
      return;
    }

    // No DeviceOnline event exists in AsyncAPI/svc-iot-device yet, so do not schedule endless
    // offline reminders that could never be cancelled automatically on reconnect.
    alertRepository.updateIncidentState(
        new AlertRepository.IncidentState(
            incidentKey,
            true,
            now,
            AlertSeverity.CRITICAL,
            event.occurredAt(),
            null,
            0,
            pond.pondId(),
            null,
            event.deviceMac(),
            null,
            null,
            null,
            event.correlationId()),
        now);

    String message =
        AlertMessageFormatter.formatDeviceOffline(
            pond.pondName(), event.deviceMac(), event.lastHeartbeatAt(), event.occurredAt());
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

  void persistAlertAndDeliveries(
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

    Set<NotifyChannel> channelsToDispatch = EnumSet.noneOf(NotifyChannel.class);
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
        channelsToDispatch.add(notifyChannel);
      }
    }

    if (!channelsToDispatch.isEmpty()) {
      triggerAfterCommit(channelsToDispatch);
    }
  }

  private void parkPendingEvent(
      UUID eventId,
      UUID pondId,
      String eventType,
      String routingKey,
      Object eventPayload,
      String correlationId,
      Instant eventOccurredAt,
      Instant now) {
    try {
      String payloadJson = objectMapper.writeValueAsString(eventPayload);
      alertRepository.insertPendingEvent(
          eventId, pondId, eventType, routingKey, payloadJson, correlationId, eventOccurredAt, now);
      LOG.info(
          "Lưu sự kiện chờ bản sao ao eventId={} type={} pondId={}", eventId, eventType, pondId);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Không thể tuần tự hóa sự kiện chờ bản sao ao", ex);
    }
  }

  private void triggerAfterCommit(Set<NotifyChannel> channels) {
    Runnable trigger = () -> channels.forEach(deliveryDispatcher::triggerChannelAsync);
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
