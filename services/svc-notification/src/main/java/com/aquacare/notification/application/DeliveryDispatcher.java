package com.aquacare.notification.application;

import com.aquacare.notification.domain.AlertRecord;
import com.aquacare.notification.domain.DeliveryRecord;
import com.aquacare.notification.domain.DeliveryResult;
import com.aquacare.notification.domain.NotificationRecipient;
import com.aquacare.notification.domain.NotificationSender;
import com.aquacare.notification.infrastructure.AlertRepository;
import com.aquacare.notification.infrastructure.AmqpConfig;
import com.aquacare.notification.infrastructure.NotificationProperties;
import com.aquacare.notification.infrastructure.ProjectionRepository;
import com.aquacare.notification.infrastructure.TelegramLinkRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Dispatches queued {@code notification_deliveries} on two isolated pools so slow/failing SMTP or
 * Telegram calls never delay real-time WebSocket delivery (<= 3s Web, <= 10s Email/Messaging).
 * Retries up to {@code maxRetries} (default 3) before publishing to {@code
 * svc-notification.<event>.dlq}.
 */
@Component
public class DeliveryDispatcher {

  private static final Logger LOG = LoggerFactory.getLogger(DeliveryDispatcher.class);
  private static final long CLAIM_LEASE_SECONDS = 30L;

  private final AlertRepository alertRepository;
  private final ProjectionRepository projectionRepository;
  private final TelegramLinkRepository telegramLinkRepository;
  private final SenderFactory senderFactory;
  private final RabbitTemplate rabbitTemplate;
  private final ObjectMapper objectMapper;
  private final TransactionTemplate transactionTemplate;
  private final NotificationProperties properties;
  private final Clock clock;

  private final AtomicBoolean wsQueued = new AtomicBoolean(false);
  private final AtomicBoolean externalQueued = new AtomicBoolean(false);
  private final ExecutorService wsExecutor =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("notif-ws-dispatcher").factory());
  private final ExecutorService externalPoller =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("notif-ext-poller").factory());
  private final ExecutorService externalExecutor;

  public DeliveryDispatcher(
      AlertRepository alertRepository,
      ProjectionRepository projectionRepository,
      TelegramLinkRepository telegramLinkRepository,
      SenderFactory senderFactory,
      RabbitTemplate rabbitTemplate,
      ObjectMapper objectMapper,
      TransactionTemplate transactionTemplate,
      NotificationProperties properties,
      Clock clock) {
    this.alertRepository = alertRepository;
    this.projectionRepository = projectionRepository;
    this.telegramLinkRepository = telegramLinkRepository;
    this.senderFactory = senderFactory;
    this.rabbitTemplate = rabbitTemplate;
    this.objectMapper = objectMapper;
    this.transactionTemplate = transactionTemplate;
    this.properties = properties;
    this.clock = clock;
    this.externalExecutor =
        Executors.newFixedThreadPool(
            properties.delivery().externalWorkers(),
            Thread.ofPlatform().daemon().name("notif-ext-dispatcher-", 1).factory());
  }

  @Scheduled(fixedDelayString = "${aquacare.delivery.poll-delay-ms:500}")
  public void pollDueDeliveries() {
    if (!properties.delivery().dispatcherEnabled()) {
      return;
    }
    triggerWebPushAsync();
    triggerExternalAsync();
  }

  public void triggerWebPushAsync() {
    if (!properties.delivery().dispatcherEnabled()) {
      return;
    }
    if (wsQueued.compareAndSet(false, true)) {
      try {
        wsExecutor.execute(() -> drainLoop(true, wsQueued));
      } catch (RejectedExecutionException ex) {
        wsQueued.set(false);
      }
    }
  }

  public void triggerExternalAsync() {
    if (!properties.delivery().dispatcherEnabled()) {
      return;
    }
    if (externalQueued.compareAndSet(false, true)) {
      try {
        externalPoller.execute(() -> drainLoop(false, externalQueued));
      } catch (RejectedExecutionException ex) {
        externalQueued.set(false);
      }
    }
  }

  private void drainLoop(boolean webPushOnly, AtomicBoolean flag) {
    try {
      while (flag.getAndSet(false)) {
        Instant now = clock.instant();
        Instant leaseUntil = now.plusSeconds(CLAIM_LEASE_SECONDS);
        List<DeliveryRecord> claimed =
            transactionTemplate.execute(
                status ->
                    alertRepository.lockDueDeliveries(
                        webPushOnly, now, leaseUntil, properties.delivery().batchSize()));
        if (claimed == null || claimed.isEmpty()) {
          return;
        }
        if (webPushOnly) {
          for (DeliveryRecord delivery : claimed) {
            processOne(delivery);
          }
        } else {
          // Process claimed external deliveries concurrently on worker pool while each DB lease
          // prevents duplicate sends during slow SMTP/Telegram timeouts.
          for (DeliveryRecord delivery : claimed) {
            externalExecutor.execute(() -> processOne(delivery));
          }
        }
        if (claimed.size() >= properties.delivery().batchSize()) {
          flag.set(true);
        }
      }
    } catch (RuntimeException ex) {
      LOG.warn(
          "Delivery dispatcher error (webPushOnly={}): {}", webPushOnly, ex.getMessage());
    }
  }

  private void processOne(DeliveryRecord delivery) {
    AlertRecord alert = alertRepository.findAlertById(delivery.alertId()).orElse(null);
    if (alert == null) {
      alertRepository.markDeliverySkipped(delivery.id(), "ALERT_NOT_FOUND", clock.instant());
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
    switch (result.outcome()) {
      case SENT -> alertRepository.markDeliverySent(delivery.id(), now);
      case SKIPPED ->
          alertRepository.markDeliverySkipped(
              delivery.id(), formatError(result), now);
      case FAILED -> handleFailure(delivery, alert, formatError(result), now);
      default -> handleFailure(delivery, alert, formatError(result), now);
    }
  }

  private NotificationRecipient resolveRecipient(java.util.UUID ownerUserId) {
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
      DeliveryRecord delivery, AlertRecord alert, String safeError, Instant now) {
    int attempts = delivery.retryCount() + 1;
    if (attempts >= delivery.maxRetries()) {
      Instant dlqPublishedAt = publishToDlq(delivery, alert, attempts, safeError, now);
      alertRepository.markDeliveryDlqFailed(
          delivery.id(), attempts, safeError, dlqPublishedAt, now);
      LOG.warn(
          "Delivery moved to DLQ deliveryId={} channel={} alertId={} attempts={} error={}",
          delivery.id(),
          delivery.channel(),
          alert.id(),
          attempts,
          safeError);
      return;
    }
    long delaySeconds = computeBackoffSeconds(attempts);
    alertRepository.markDeliveryRetrying(
        delivery.id(), attempts, safeError, now.plusSeconds(delaySeconds), now);
    LOG.warn(
        "Delivery failed, scheduled retry deliveryId={} channel={} attempt={}/{} delay={}s"
            + " error={}",
        delivery.id(),
        delivery.channel(),
        attempts,
        delivery.maxRetries(),
        delaySeconds,
        safeError);
  }

  private Instant publishToDlq(
      DeliveryRecord delivery, AlertRecord alert, int attempts, String safeError, Instant now) {
    String dlqRoutingKey = AmqpConfig.dlqRoutingKeyFor(delivery.routingKey());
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
      byte[] bytes = objectMapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
      MessageProperties props = new MessageProperties();
      props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
      props.setContentEncoding(StandardCharsets.UTF_8.name());
      props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
      props.setCorrelationId(alert.correlationId());
      props.setMessageId(delivery.id().toString());
      rabbitTemplate.send(AmqpConfig.DEAD_LETTER_EXCHANGE, dlqRoutingKey, new Message(bytes, props));
      return now;
    } catch (JsonProcessingException | RuntimeException ex) {
      LOG.warn(
          "Could not publish failed delivery {} to DLQ {}: {}",
          delivery.id(),
          dlqRoutingKey,
          ex.getClass().getSimpleName());
      return null;
    }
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
    wsExecutor.shutdown();
    externalPoller.shutdown();
    externalExecutor.shutdown();
    try {
      wsExecutor.awaitTermination(3, TimeUnit.SECONDS);
      externalPoller.awaitTermination(3, TimeUnit.SECONDS);
      externalExecutor.awaitTermination(3, TimeUnit.SECONDS);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      wsExecutor.shutdownNow();
      externalPoller.shutdownNow();
      externalExecutor.shutdownNow();
    }
  }
}
