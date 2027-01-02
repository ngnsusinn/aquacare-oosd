package com.aquacare.notification.application;

import com.aquacare.notification.domain.AlertRecord;
import com.aquacare.notification.domain.DeliveryRecord;
import com.aquacare.notification.domain.DeliveryResult;
import com.aquacare.notification.domain.NotificationRecipient;
import com.aquacare.notification.domain.NotificationSender;
import com.aquacare.notification.domain.NotifyChannel;
import com.aquacare.notification.infrastructure.AlertRepository;
import com.aquacare.notification.infrastructure.AmqpConfig;
import com.aquacare.notification.infrastructure.DlqOutboxRelay;
import com.aquacare.notification.infrastructure.NotificationProperties;
import com.aquacare.notification.infrastructure.ProjectionRepository;
import com.aquacare.notification.infrastructure.TelegramLinkRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Dispatches {@code notification_deliveries} through three completely isolated per-channel lanes
 * ({@code WEB_PUSH}, {@code EMAIL}, {@code MESSAGING}) so slow SMTP never starves Telegram or
 * WebSocket (r5121719723). Rows are claimed ONLY when a free worker permit exists and every send
 * and terminal DB update checks the per-row lease fencing token (r5121719727). Exhausted retries
 * persist a durable {@code dlq_outbox} request atomically with {@code DLQ_FAILED} (r5121719712).
 */
@Component
public class DeliveryDispatcher {

  private static final Logger LOG = LoggerFactory.getLogger(DeliveryDispatcher.class);

  private final AlertRepository alertRepository;
  private final ProjectionRepository projectionRepository;
  private final TelegramLinkRepository telegramLinkRepository;
  private final SenderFactory senderFactory;
  private final DlqOutboxRelay dlqOutboxRelay;
  private final ObjectMapper objectMapper;
  private final TransactionTemplate transactionTemplate;
  private final NotificationProperties properties;
  private final Clock clock;
  private final Map<NotifyChannel, ChannelLane> lanes = new EnumMap<>(NotifyChannel.class);

  public DeliveryDispatcher(
      AlertRepository alertRepository,
      ProjectionRepository projectionRepository,
      TelegramLinkRepository telegramLinkRepository,
      SenderFactory senderFactory,
      DlqOutboxRelay dlqOutboxRelay,
      ObjectMapper objectMapper,
      TransactionTemplate transactionTemplate,
      NotificationProperties properties,
      Clock clock) {
    this.alertRepository = alertRepository;
    this.projectionRepository = projectionRepository;
    this.telegramLinkRepository = telegramLinkRepository;
    this.senderFactory = senderFactory;
    this.dlqOutboxRelay = dlqOutboxRelay;
    this.objectMapper = objectMapper;
    this.transactionTemplate = transactionTemplate;
    this.properties = properties;
    this.clock = clock;

    lanes.put(
        NotifyChannel.WEB_PUSH,
        new ChannelLane(NotifyChannel.WEB_PUSH, properties.delivery().wsWorkers()));
    lanes.put(
        NotifyChannel.EMAIL,
        new ChannelLane(NotifyChannel.EMAIL, properties.delivery().emailWorkers()));
    lanes.put(
        NotifyChannel.MESSAGING,
        new ChannelLane(NotifyChannel.MESSAGING, properties.delivery().messagingWorkers()));
  }

  @Scheduled(fixedDelayString = "${aquacare.delivery.poll-delay-ms:500}")
  public void pollDueDeliveries() {
    if (!properties.delivery().dispatcherEnabled()) {
      return;
    }
    for (NotifyChannel channel : NotifyChannel.values()) {
      triggerChannelAsync(channel);
    }
  }

  public void triggerChannelAsync(NotifyChannel channel) {
    if (!properties.delivery().dispatcherEnabled()) {
      return;
    }
    ChannelLane lane = lanes.get(channel);
    if (lane == null) {
      return;
    }
    if (lane.wakeQueued.compareAndSet(false, true)) {
      try {
        lane.poller.execute(() -> drainLane(lane));
      } catch (RejectedExecutionException ex) {
        lane.wakeQueued.set(false);
      }
    }
  }

  private void drainLane(ChannelLane lane) {
    try {
      while (lane.wakeQueued.getAndSet(false)) {
        int maxClaim = Math.min(lane.workers, properties.delivery().batchSize());
        int granted = acquireUpTo(lane.permits, maxClaim);
        if (granted == 0) {
          return;
        }
        List<AlertRepository.ClaimedDelivery> claimed;
        try {
          Instant now = clock.instant();
          Instant leaseUntil = now.plusSeconds(properties.delivery().leaseSeconds());
          claimed =
              transactionTemplate.execute(
                  status ->
                      alertRepository.claimDueDeliveries(lane.channel, now, leaseUntil, granted));
        } catch (RuntimeException ex) {
          lane.permits.release(granted);
          throw ex;
        }
        if (claimed == null || claimed.isEmpty()) {
          lane.permits.release(granted);
          return;
        }
        int unused = granted - claimed.size();
        if (unused > 0) {
          lane.permits.release(unused);
        }
        for (AlertRepository.ClaimedDelivery item : claimed) {
          try {
            lane.executor.execute(() -> runWorker(lane, item));
          } catch (RejectedExecutionException ex) {
            lane.permits.release();
            alertRepository.releaseLease(item.delivery().id(), item.leaseToken(), clock.instant());
          }
        }
        if (claimed.size() == granted && lane.permits.availablePermits() > 0) {
          lane.wakeQueued.set(true);
        }
      }
    } catch (RuntimeException ex) {
      LOG.warn("Delivery lane {} error: {}", lane.channel, ex.getMessage());
    }
  }

  private void runWorker(ChannelLane lane, AlertRepository.ClaimedDelivery item) {
    try {
      processOne(item.delivery(), item.leaseToken());
    } finally {
      lane.permits.release();
      triggerChannelAsync(lane.channel);
    }
  }

  private void processOne(DeliveryRecord delivery, UUID leaseToken) {
    Instant preSendNow = clock.instant();
    Instant renewedUntil = preSendNow.plusSeconds(properties.delivery().leaseSeconds());
    // Fence against lease expiry before touching any external channel or WebSocket.
    if (!alertRepository.renewLease(delivery.id(), leaseToken, preSendNow, renewedUntil)) {
      LOG.warn(
          "Bỏ qua gửi vì mất quyền xử lý deliveryId={} channel={}",
          delivery.id(),
          delivery.channel());
      return;
    }

    AlertRecord alert = alertRepository.findAlertById(delivery.alertId()).orElse(null);
    if (alert == null) {
      alertRepository.markDeliverySkipped(
          delivery.id(), leaseToken, "ALERT_NOT_FOUND", clock.instant());
      return;
    }

    NotificationRecipient recipient = resolveRecipient(alert.ownerUserId());
    DeliveryResult result;
    try {
      NotificationSender sender = senderFactory.forChannel(delivery.channel());
      result = sender.send(recipient, alert);
    } catch (RuntimeException ex) {
      result = DeliveryResult.failed("SENDER_EXCEPTION", ex.getClass().getSimpleName());
    }

    Instant now = clock.instant();
    boolean updated;
    switch (result.outcome()) {
      case SENT -> updated = alertRepository.markDeliverySent(delivery.id(), leaseToken, now);
      case SKIPPED ->
          updated =
              alertRepository.markDeliverySkipped(
                  delivery.id(), leaseToken, formatError(result), now);
      default -> {
        handleFailure(delivery, leaseToken, alert, formatError(result), now);
        return;
      }
    }
    if (!updated) {
      LOG.warn(
          "Không cập nhật kết quả {} vì mất quyền xử lý deliveryId={} channel={}",
          result.outcome(),
          delivery.id(),
          delivery.channel());
    }
  }

  private NotificationRecipient resolveRecipient(UUID ownerUserId) {
    ProjectionRepository.UserContactRow contact =
        projectionRepository.findUserContact(ownerUserId).orElse(null);
    Long chatId =
        telegramLinkRepository
            .findByUserId(ownerUserId)
            .map(TelegramLinkRepository.TelegramLinkRow::chatId)
            .orElse(null);
    return new NotificationRecipient(
        ownerUserId,
        contact == null ? null : contact.fullName(),
        contact == null ? null : contact.email(),
        chatId);
  }

  private void handleFailure(
      DeliveryRecord delivery, UUID leaseToken, AlertRecord alert, String safeError, Instant now) {
    int attempts = delivery.retryCount() + 1;
    if (attempts >= delivery.maxRetries()) {
      String dlqRoutingKey = AmqpConfig.dlqRoutingKeyFor(delivery.routingKey());
      String payloadJson = buildDlqPayload(delivery, alert, attempts, safeError, now);
      Boolean moved =
          transactionTemplate.execute(
              status -> {
                boolean updated =
                    alertRepository.markDeliveryDlqFailed(
                        delivery.id(), leaseToken, attempts, safeError, now);
                if (!updated) {
                  return false;
                }
                alertRepository.insertDlqOutbox(
                    UUID.randomUUID(),
                    delivery.id(),
                    AmqpConfig.DEAD_LETTER_EXCHANGE,
                    dlqRoutingKey,
                    alert.correlationId(),
                    payloadJson,
                    now);
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                  TransactionSynchronizationManager.registerSynchronization(
                      new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                          dlqOutboxRelay.triggerAsync();
                        }
                      });
                }
                return true;
              });
      if (Boolean.TRUE.equals(moved)) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
          dlqOutboxRelay.triggerAsync();
        }
        LOG.warn(
            "Delivery queued for DLQ outbox deliveryId={} channel={} alertId={} attempts={}"
                + " error={}",
            delivery.id(),
            delivery.channel(),
            alert.id(),
            attempts,
            safeError);
      } else {
        LOG.warn(
            "Bỏ qua chuyển DLQ vì mất quyền xử lý deliveryId={} channel={}",
            delivery.id(),
            delivery.channel());
      }
      return;
    }
    long delaySeconds = computeBackoffSeconds(attempts);
    boolean updated =
        alertRepository.markDeliveryRetrying(
            delivery.id(), leaseToken, attempts, safeError, now.plusSeconds(delaySeconds), now);
    if (updated) {
      LOG.warn(
          "Delivery failed, scheduled retry deliveryId={} channel={} attempt={}/{} delay={}s"
              + " error={}",
          delivery.id(),
          delivery.channel(),
          attempts,
          delivery.maxRetries(),
          delaySeconds,
          safeError);
    } else {
      LOG.warn(
          "Bỏ qua lập lịch retry vì mất quyền xử lý deliveryId={} channel={}",
          delivery.id(),
          delivery.channel());
    }
  }

  private String buildDlqPayload(
      DeliveryRecord delivery, AlertRecord alert, int attempts, String safeError, Instant now) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("deliveryId", delivery.id().toString());
    payload.put("alertId", alert.id().toString());
    payload.put("eventId", delivery.eventId().toString());
    payload.put("eventType", delivery.eventType());
    payload.put("routingKey", delivery.routingKey());
    payload.put("channel", delivery.channel().name());
    payload.put("pondId", alert.pondId().toString());
    payload.put("ownerUserId", alert.ownerUserId().toString());
    payload.put("severity", alert.severity().name());
    payload.put("attempts", attempts);
    payload.put("error", safeError);
    payload.put("failedAt", now.toString());
    payload.put("correlationId", alert.correlationId());
    try {
      return objectMapper.writeValueAsString(payload);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Không thể tuần tự hóa payload DLQ outbox", ex);
    }
  }

  private static int acquireUpTo(Semaphore semaphore, int maxPermits) {
    int acquired = 0;
    while (acquired < maxPermits && semaphore.tryAcquire()) {
      acquired++;
    }
    return acquired;
  }

  private long computeBackoffSeconds(int attempt) {
    long base = properties.delivery().baseRetryDelaySeconds();
    if (base <= 0L) {
      return 0L;
    }
    return base * (1L << Math.min(Math.max(attempt - 1, 0), 4));
  }

  private static String formatError(DeliveryResult result) {
    if (result.errorCode() == null && result.safeErrorMessage() == null) {
      return "UNKNOWN_ERROR";
    }
    if (result.safeErrorMessage() == null || result.safeErrorMessage().isBlank()) {
      return result.errorCode();
    }
    if (result.errorCode() == null || result.errorCode().isBlank()) {
      return truncate(result.safeErrorMessage());
    }
    return truncate(result.errorCode() + ": " + result.safeErrorMessage());
  }

  private static String truncate(String text) {
    return text.length() <= 500 ? text : text.substring(0, 500);
  }

  @PreDestroy
  void shutdown() {
    for (ChannelLane lane : lanes.values()) {
      lane.poller.shutdown();
      lane.executor.shutdown();
    }
    for (ChannelLane lane : lanes.values()) {
      try {
        if (!lane.poller.awaitTermination(2, TimeUnit.SECONDS)) {
          lane.poller.shutdownNow();
        }
        if (!lane.executor.awaitTermination(2, TimeUnit.SECONDS)) {
          lane.executor.shutdownNow();
        }
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        lane.poller.shutdownNow();
        lane.executor.shutdownNow();
      }
    }
  }

  private static final class ChannelLane {
    final NotifyChannel channel;
    final int workers;
    final Semaphore permits;
    final AtomicBoolean wakeQueued = new AtomicBoolean(false);
    final ExecutorService poller;
    final ExecutorService executor;

    ChannelLane(NotifyChannel channel, int workers) {
      String label = channel.name().toLowerCase(Locale.ROOT);
      this.channel = channel;
      this.workers = workers;
      this.permits = new Semaphore(workers);
      this.poller =
          Executors.newSingleThreadExecutor(
              Thread.ofPlatform().daemon().name("notif-" + label + "-poller").factory());
      this.executor =
          Executors.newFixedThreadPool(
              workers,
              Thread.ofPlatform().daemon().name("notif-" + label + "-worker-", 1).factory());
    }
  }
}
