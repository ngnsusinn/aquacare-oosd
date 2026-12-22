package com.aquacare.iotdevice.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Claims pending rows in {@code iot_device_schema.outbox_events} with {@code FOR UPDATE SKIP
 * LOCKED} and publishes them to RabbitMQ.
 */
@Component
public class DeviceOutboxRelayProcessor {

  private static final Logger LOGGER = LoggerFactory.getLogger(DeviceOutboxRelayProcessor.class);
  private static final int MAX_BACKOFF_SHIFT = 10;
  private static final int MAX_ERROR_LENGTH = 1000;

  private final DeviceOutboxRepository outboxRepository;
  private final RabbitTemplate rabbitTemplate;
  private final DeviceOutboxProperties properties;
  private final Clock clock;

  public DeviceOutboxRelayProcessor(
      DeviceOutboxRepository outboxRepository,
      RabbitTemplate rabbitTemplate,
      DeviceOutboxProperties properties,
      Clock clock) {
    this.outboxRepository = outboxRepository;
    this.rabbitTemplate = rabbitTemplate;
    this.properties = properties;
    this.clock = clock;
  }

  @Transactional
  public int processBatch() {
    Instant now = clock.instant();
    List<DeviceOutboxEvent> batch =
        outboxRepository.lockNextPendingBatch(now, properties.batchSize());
    if (batch.isEmpty()) {
      return 0;
    }

    for (DeviceOutboxEvent event : batch) {
      publishSingle(event, now);
    }
    return batch.size();
  }

  private void publishSingle(DeviceOutboxEvent event, Instant now) {
    String previousCorrelationId = MDC.get(CorrelationIdContext.MDC_KEY);
    MDC.put(CorrelationIdContext.MDC_KEY, event.correlationId());
    try {
      MessageProperties messageProperties = new MessageProperties();
      messageProperties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
      messageProperties.setContentEncoding(StandardCharsets.UTF_8.name());
      messageProperties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
      messageProperties.setMessageId(event.id().toString());
      messageProperties.setCorrelationId(event.correlationId());
      messageProperties.setType(event.eventType());

      Message message =
          new Message(event.payload().getBytes(StandardCharsets.UTF_8), messageProperties);
      rabbitTemplate.send(properties.exchange(), event.routingKey(), message);
      outboxRepository.markPublished(event.id(), clock.instant());
      LOGGER.info(
          "Published outbox event id={} type={} routingKey={}",
          event.id(),
          event.eventType(),
          event.routingKey());
    } catch (RuntimeException ex) {
      int nextRetryCount = event.retryCount() + 1;
      long delaySeconds = computeBackoffSeconds(event.retryCount());
      Instant nextRetryAt = now.plusSeconds(delaySeconds);
      OutboxStatus nextStatus =
          properties.maxRetries() > 0 && nextRetryCount >= properties.maxRetries()
              ? OutboxStatus.FAILED
              : OutboxStatus.PENDING;
      outboxRepository.recordFailure(
          event.id(), nextRetryCount, nextStatus, truncate(ex.getMessage()), nextRetryAt);
      LOGGER.warn(
          "Failed to publish outbox event id={} type={} routingKey={} retryCount={} status={}: {}",
          event.id(),
          event.eventType(),
          event.routingKey(),
          nextRetryCount,
          nextStatus,
          ex.getMessage());
    } finally {
      if (previousCorrelationId == null) {
        MDC.remove(CorrelationIdContext.MDC_KEY);
      } else {
        MDC.put(CorrelationIdContext.MDC_KEY, previousCorrelationId);
      }
    }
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
}
