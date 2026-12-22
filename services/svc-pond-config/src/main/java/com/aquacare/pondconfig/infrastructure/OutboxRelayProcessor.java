package com.aquacare.pondconfig.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
 * Claims pending outbox rows with FOR UPDATE SKIP LOCKED and publishes them to RabbitMQ.
 */
@Component
public class OutboxRelayProcessor {

  private static final Logger LOGGER = LoggerFactory.getLogger(OutboxRelayProcessor.class);
  private static final int MAX_BACKOFF_SHIFT = 10;

  private final OutboxEventRepository outboxEventRepository;
  private final RabbitTemplate rabbitTemplate;
  private final OutboxProperties properties;

  public OutboxRelayProcessor(
      OutboxEventRepository outboxEventRepository,
      RabbitTemplate rabbitTemplate,
      OutboxProperties properties) {
    this.outboxEventRepository = outboxEventRepository;
    this.rabbitTemplate = rabbitTemplate;
    this.properties = properties;
  }

  /**
   * Claims and processes up to {@code batchSize} pending outbox rows.
   *
   * @return number of claimed rows processed in this batch (published or rescheduled with backoff)
   */
  @Transactional
  public int processBatch() {
    Instant now = Instant.now();
    List<OutboxEvent> batch =
        outboxEventRepository.lockNextPendingBatch(
            OffsetDateTime.ofInstant(now, ZoneOffset.UTC), properties.batchSize());
    if (batch.isEmpty()) {
      return 0;
    }

    for (OutboxEvent event : batch) {
      publishSingle(event, now);
    }
    outboxEventRepository.saveAll(batch);
    return batch.size();
  }

  private boolean publishSingle(OutboxEvent event, Instant now) {
    String previousCorrelationId = MDC.get(CorrelationIdContext.MDC_KEY);
    MDC.put(CorrelationIdContext.MDC_KEY, event.getCorrelationId());
    try {
      MessageProperties messageProperties = new MessageProperties();
      messageProperties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
      messageProperties.setContentEncoding(StandardCharsets.UTF_8.name());
      messageProperties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
      messageProperties.setMessageId(event.getId().toString());
      messageProperties.setCorrelationId(event.getCorrelationId());
      messageProperties.setType(event.getEventType());

      Message message =
          new Message(event.getPayload().getBytes(StandardCharsets.UTF_8), messageProperties);
      rabbitTemplate.send(properties.exchange(), event.getRoutingKey(), message);
      event.markPublished(Instant.now());
      LOGGER.info(
          "Published outbox event id={} type={} routingKey={}",
          event.getId(),
          event.getEventType(),
          event.getRoutingKey());
      return true;
    } catch (RuntimeException ex) {
      long delaySeconds = computeBackoffSeconds(event.getRetryCount());
      Instant nextRetryAt = now.plusSeconds(delaySeconds);
      event.recordFailure(ex.getMessage(), nextRetryAt, properties.maxRetries());
      LOGGER.warn(
          "Failed to publish outbox event id={} type={} routingKey={} retryCount={} status={}: {}",
          event.getId(),
          event.getEventType(),
          event.getRoutingKey(),
          event.getRetryCount(),
          event.getStatus(),
          ex.getMessage());
      return false;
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
}
