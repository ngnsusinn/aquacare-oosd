package com.aquacare.identity.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import com.rabbitmq.client.ShutdownSignalException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.AmqpIOException;
import org.springframework.amqp.AmqpResourceNotAvailableException;
import org.springframework.amqp.AmqpTimeoutException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Claims head-of-line pending rows per aggregate from {@code identity_schema.outbox_events} and
 * publishes them to RabbitMQ with Publisher Confirms.
 */
@Component
public class IdentityOutboxRelayProcessor {

  private static final Logger LOGGER = LoggerFactory.getLogger(IdentityOutboxRelayProcessor.class);
  private static final int MAX_BACKOFF_SHIFT = 10;
  private static final int MAX_ERROR_LENGTH = 1000;

  private final IdentityOutboxRepository outboxRepository;
  private final RabbitTemplate rabbitTemplate;
  private final IdentityOutboxProperties properties;
  private final AtomicInteger consecutiveBrokerFailures = new AtomicInteger(0);

  public IdentityOutboxRelayProcessor(
      IdentityOutboxRepository outboxRepository,
      RabbitTemplate rabbitTemplate,
      IdentityOutboxProperties properties) {
    this.outboxRepository = outboxRepository;
    this.rabbitTemplate = rabbitTemplate;
    this.properties = properties;
  }

  @Transactional
  public BatchResult processBatch() {
    List<IdentityOutboxEvent> batch =
        outboxRepository.lockNextPendingBatch(Instant.now(), properties.batchSize());
    if (batch.isEmpty()) {
      return BatchResult.empty();
    }

    int attemptedCount = 0;
    int progressedCount = 0;
    boolean brokerUnavailable = false;
    for (IdentityOutboxEvent event : batch) {
      attemptedCount++;
      PublishOutcome outcome = publishSingle(event);
      if (outcome.progressed()) {
        progressedCount++;
      }
      if (outcome.brokerUnavailable()) {
        brokerUnavailable = true;
        int remaining = batch.size() - attemptedCount;
        if (remaining > 0) {
          LOGGER.warn(
              "Stopping identity outbox batch early with {} remaining event(s) due to broker"
                  + " connection failure",
              remaining);
        }
        break;
      }
    }
    return new BatchResult(batch.size(), progressedCount, brokerUnavailable);
  }

  private PublishOutcome publishSingle(IdentityOutboxEvent event) {
    String previousCorrelationId = MDC.get(CorrelationIdContext.MDC_KEY);
    MDC.put(CorrelationIdContext.MDC_KEY, event.correlationId());
    try {
      ensurePublisherConfirmsEnabled();

      MessageProperties messageProperties = new MessageProperties();
      messageProperties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
      messageProperties.setContentEncoding(StandardCharsets.UTF_8.name());
      messageProperties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
      messageProperties.setMessageId(event.id().toString());
      messageProperties.setCorrelationId(event.correlationId());
      messageProperties.setType(event.eventType());

      Message message =
          new Message(event.payload().getBytes(StandardCharsets.UTF_8), messageProperties);
      CorrelationData correlationData = new CorrelationData(event.id().toString());
      rabbitTemplate.send(properties.exchange(), event.routingKey(), message, correlationData);
      awaitBrokerConfirm(correlationData);

      outboxRepository.markPublished(event.id(), Instant.now());
      consecutiveBrokerFailures.set(0);
      LOGGER.info(
          "Published outbox event id={} type={} routingKey={}",
          event.id(),
          event.eventType(),
          event.routingKey());
      return new PublishOutcome(true, false);
    } catch (RuntimeException ex) {
      Instant failedAt = Instant.now();
      boolean brokerUnavailable = isBrokerConnectionFailure(ex);
      int nextRetryCount;
      long delaySeconds;
      String nextStatus;
      if (brokerUnavailable) {
        // Broker outages must not consume maxRetries, otherwise user sync events stick in FAILED.
        int attempt =
            consecutiveBrokerFailures.updateAndGet(v -> Math.min(v + 1, MAX_BACKOFF_SHIFT + 1)) - 1;
        nextRetryCount = event.retryCount();
        delaySeconds = computeBackoffSeconds(attempt);
        nextStatus = IdentityOutboxEvent.STATUS_PENDING;
      } else {
        consecutiveBrokerFailures.set(0);
        nextRetryCount = event.retryCount() + 1;
        delaySeconds = computeBackoffSeconds(event.retryCount());
        nextStatus =
            properties.maxRetries() > 0 && nextRetryCount >= properties.maxRetries()
                ? IdentityOutboxEvent.STATUS_FAILED
                : IdentityOutboxEvent.STATUS_PENDING;
      }
      String errorMessage = extractErrorMessage(ex);
      outboxRepository.recordFailure(
          event.id(),
          nextRetryCount,
          nextStatus,
          truncate(errorMessage),
          failedAt.plusSeconds(delaySeconds));
      LOGGER.warn(
          "Failed to publish outbox event id={} type={} routingKey={} retryCount={} status={}"
              + " brokerUnavailable={}: {}",
          event.id(),
          event.eventType(),
          event.routingKey(),
          nextRetryCount,
          nextStatus,
          brokerUnavailable,
          errorMessage);
      return new PublishOutcome(
          !IdentityOutboxEvent.STATUS_PENDING.equals(nextStatus), brokerUnavailable);
    } finally {
      if (previousCorrelationId == null) {
        MDC.remove(CorrelationIdContext.MDC_KEY);
      } else {
        MDC.put(CorrelationIdContext.MDC_KEY, previousCorrelationId);
      }
    }
  }

  private void ensurePublisherConfirmsEnabled() {
    ConnectionFactory connectionFactory = rabbitTemplate.getConnectionFactory();
    if (connectionFactory != null && !connectionFactory.isPublisherConfirms()) {
      throw new IllegalStateException(
          "RabbitMQ publisher confirms must be enabled for outbox publishing");
    }
  }

  private void awaitBrokerConfirm(CorrelationData correlationData) {
    try {
      CorrelationData.Confirm confirm =
          correlationData
              .getFuture()
              .get(properties.publishConfirmTimeoutMs(), TimeUnit.MILLISECONDS);
      if (confirm == null) {
        throw new AmqpException("RabbitMQ returned an empty publisher confirm");
      }
      if (!confirm.isAck()) {
        String reason = confirm.getReason();
        String detail =
            (reason == null || reason.isBlank()) ? "broker rejected message (nack)" : reason;
        throw new AmqpException("RabbitMQ publisher confirm failed: " + detail);
      }
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new AmqpException("Interrupted while waiting for RabbitMQ publisher confirm", ex);
    } catch (TimeoutException ex) {
      throw new AmqpTimeoutException(
          "Timed out waiting for RabbitMQ publisher confirm after "
              + properties.publishConfirmTimeoutMs()
              + "ms");
    } catch (ExecutionException ex) {
      Throwable cause = ex.getCause();
      if (cause instanceof RuntimeException runtimeEx) {
        throw runtimeEx;
      }
      throw new AmqpException(
          "Failed while awaiting RabbitMQ publisher confirm", cause != null ? cause : ex);
    }
  }

  private boolean isBrokerConnectionFailure(Throwable ex) {
    Throwable current = ex;
    while (current != null) {
      if (current instanceof AmqpConnectException
          || current instanceof AmqpIOException
          || current instanceof AmqpResourceNotAvailableException
          || current instanceof AmqpTimeoutException
          || (current instanceof ShutdownSignalException sse && sse.isHardError())
          || current instanceof IOException
          || current instanceof TimeoutException
          || current instanceof InterruptedException) {
        return true;
      }
      current = current.getCause();
    }
    return false;
  }

  private static String extractErrorMessage(Throwable ex) {
    if (ex.getMessage() != null && !ex.getMessage().isBlank()) {
      return ex.getMessage();
    }
    return ex.getClass().getSimpleName();
  }

  private long computeBackoffSeconds(int currentRetries) {
    int shift = Math.min(Math.max(currentRetries, 0), MAX_BACKOFF_SHIFT);
    long base = properties.baseRetryDelaySeconds();
    long cap = properties.maxRetryDelaySeconds();
    long factor = 1L << shift;
    if (base > cap / factor) {
      return cap;
    }
    return Math.min(cap, base * factor);
  }

  private static String truncate(String message) {
    if (message == null) {
      return "Unknown publish failure";
    }
    return message.length() <= MAX_ERROR_LENGTH
        ? message
        : message.substring(0, MAX_ERROR_LENGTH);
  }

  private record PublishOutcome(boolean progressed, boolean brokerUnavailable) {}

  /** Outcome of a single outbox relay batch transaction. */
  public record BatchResult(int claimedCount, int progressedCount, boolean brokerUnavailable) {

    public static BatchResult empty() {
      return new BatchResult(0, 0, false);
    }

    public boolean shouldContinue() {
      return !brokerUnavailable && progressedCount > 0;
    }
  }
}
