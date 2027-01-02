package com.aquacare.notification.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.AmqpTimeoutException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Relays persisted {@code notification_schema.dlq_outbox} rows to RabbitMQ DLQs using publisher
 * confirms and mandatory routing return checks so DLQ payloads are never lost when RabbitMQ is down
 * or unroutable (r5121719712).
 */
@Component
public class DlqOutboxRelay {

  private static final Logger LOG = LoggerFactory.getLogger(DlqOutboxRelay.class);
  private static final int MAX_BACKOFF_SHIFT = 10;
  private static final int MAX_ERROR_LENGTH = 500;

  private final AlertRepository alertRepository;
  private final RabbitTemplate rabbitTemplate;
  private final TransactionTemplate transactionTemplate;
  private final NotificationProperties.DlqOutbox config;
  private final Clock clock;

  private final AtomicBoolean triggerQueued = new AtomicBoolean(false);
  private final ExecutorService executor =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("notif-dlq-outbox-relay").factory());

  public DlqOutboxRelay(
      AlertRepository alertRepository,
      RabbitTemplate rabbitTemplate,
      TransactionTemplate transactionTemplate,
      NotificationProperties properties,
      Clock clock) {
    this.alertRepository = alertRepository;
    this.rabbitTemplate = rabbitTemplate;
    this.transactionTemplate = transactionTemplate;
    this.config = properties.dlqOutbox();
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "${aquacare.dlq-outbox.poll-delay-ms:1000}")
  public void pollPending() {
    if (!config.relayEnabled()) {
      return;
    }
    triggerAsync();
  }

  public void triggerAsync() {
    if (!config.relayEnabled()) {
      return;
    }
    if (triggerQueued.compareAndSet(false, true)) {
      try {
        executor.execute(this::drainQueued);
      } catch (RejectedExecutionException ex) {
        triggerQueued.set(false);
      }
    }
  }

  private void drainQueued() {
    try {
      while (triggerQueued.getAndSet(false)) {
        boolean progressed = Boolean.TRUE.equals(transactionTemplate.execute(s -> processBatch()));
        if (progressed) {
          triggerQueued.set(true);
        }
      }
    } catch (RuntimeException ex) {
      LOG.warn("DLQ outbox relay encountered an error: {}", ex.getMessage());
    }
  }

  private boolean processBatch() {
    Instant batchStart = clock.instant();
    List<AlertRepository.DlqOutboxRow> rows =
        alertRepository.lockDueDlqOutbox(batchStart, config.batchSize());
    if (rows.isEmpty()) {
      return false;
    }
    boolean anyPublished = false;
    for (AlertRepository.DlqOutboxRow row : rows) {
      if (publishSingle(row)) {
        anyPublished = true;
      } else {
        // Stop draining on failure so broker outages back off cleanly.
        break;
      }
    }
    return anyPublished && rows.size() >= config.batchSize();
  }

  private boolean publishSingle(AlertRepository.DlqOutboxRow row) {
    String previous = MDC.get(CorrelationIdContext.MDC_KEY);
    MDC.put(CorrelationIdContext.MDC_KEY, row.correlationId());
    try {
      MessageProperties props = new MessageProperties();
      props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
      props.setContentEncoding(StandardCharsets.UTF_8.name());
      props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
      props.setCorrelationId(row.correlationId());
      props.setMessageId(row.deliveryId().toString());

      CorrelationData correlationData = new CorrelationData(row.id().toString());
      Message message = new Message(row.payload().getBytes(StandardCharsets.UTF_8), props);
      ensureConfirmsAndReturnsEnabled(message);
      rabbitTemplate.send(row.exchangeName(), row.routingKey(), message, correlationData);
      awaitRoutedConfirm(correlationData);

      alertRepository.markDlqOutboxPublished(row.id(), row.deliveryId(), clock.instant());
      LOG.info(
          "Published DLQ outbox id={} deliveryId={} routingKey={}",
          row.id(),
          row.deliveryId(),
          row.routingKey());
      return true;
    } catch (RuntimeException ex) {
      int nextRetryCount = row.retryCount() + 1;
      long delaySeconds = computeBackoffSeconds(row.retryCount());
      Instant failedAt = clock.instant();
      String safeError = truncate(ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
      alertRepository.recordDlqOutboxFailure(
          row.id(), nextRetryCount, safeError, failedAt.plusSeconds(delaySeconds));
      LOG.warn(
          "Failed to publish DLQ outbox id={} deliveryId={} routingKey={} retry={} delay={}s: {}",
          row.id(),
          row.deliveryId(),
          row.routingKey(),
          nextRetryCount,
          delaySeconds,
          safeError);
      return false;
    } finally {
      if (previous == null) {
        MDC.remove(CorrelationIdContext.MDC_KEY);
      } else {
        MDC.put(CorrelationIdContext.MDC_KEY, previous);
      }
    }
  }

  private void ensureConfirmsAndReturnsEnabled(Message message) {
    ConnectionFactory cf = rabbitTemplate.getConnectionFactory();
    if (cf != null && (!cf.isPublisherConfirms() || !cf.isPublisherReturns())) {
      throw new IllegalStateException(
          "RabbitMQ publisher confirms and returns must be enabled for DLQ outbox");
    }
    if (!rabbitTemplate.isMandatoryFor(message)) {
      throw new IllegalStateException("RabbitMQ mandatory routing must be enabled for DLQ outbox");
    }
  }

  private void awaitRoutedConfirm(CorrelationData correlationData) {
    try {
      CorrelationData.Confirm confirm =
          correlationData
              .getFuture()
              .get(config.publishConfirmTimeoutMs(), TimeUnit.MILLISECONDS);
      if (correlationData.getReturned() != null) {
        throw new AmqpException(
            "DLQ message returned unroutable: replyText="
                + correlationData.getReturned().getReplyText());
      }
      if (confirm == null) {
        throw new AmqpException("RabbitMQ returned empty publisher confirm for DLQ message");
      }
      if (!confirm.isAck()) {
        String reason = confirm.getReason();
        throw new AmqpException(
            "RabbitMQ broker nacked DLQ message: "
                + (reason == null || reason.isBlank() ? "nack" : reason));
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new AmqpException("Interrupted awaiting DLQ publisher confirm", ex);
    } catch (TimeoutException ex) {
      throw new AmqpTimeoutException(
          "Timed out awaiting DLQ confirm after " + config.publishConfirmTimeoutMs() + "ms");
    } catch (ExecutionException ex) {
      Throwable cause = ex.getCause();
      if (cause instanceof RuntimeException runtimeEx) {
        throw runtimeEx;
      }
      throw new AmqpException("Failed awaiting DLQ publisher confirm", cause != null ? cause : ex);
    }
  }

  private long computeBackoffSeconds(int currentRetries) {
    int shift = Math.min(Math.max(currentRetries, 0), MAX_BACKOFF_SHIFT);
    long base = config.baseRetryDelaySeconds();
    long cap = config.maxRetryDelaySeconds();
    long factor = 1L << shift;
    if (base > cap / factor) {
      return cap;
    }
    return Math.min(cap, base * factor);
  }

  private static String truncate(String text) {
    return text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
  }

  @PreDestroy
  void shutdown() {
    executor.shutdown();
    try {
      if (!executor.awaitTermination(3, TimeUnit.SECONDS)) {
        executor.shutdownNow();
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      executor.shutdownNow();
    }
  }
}
