package com.aquacare.notification.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import com.aquacare.notification.application.AlertConsumerService;
import com.aquacare.notification.application.ProjectionSyncService;
import com.aquacare.notification.domain.DeviceOfflineEvent;
import com.aquacare.notification.domain.PondNotificationProfileUpdatedEvent;
import com.aquacare.notification.domain.SensorMaskChangedEvent;
import com.aquacare.notification.domain.ThresholdBreachedEvent;
import com.aquacare.notification.domain.ThresholdRecoveredEvent;
import com.aquacare.notification.domain.UserContactUpdatedEvent;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * RabbitMQ consumers for alert events and local projection sync events (AsyncAPI 2.6, V-36).
 * Malformed payloads bypass retries and route directly to {@code <service>.<event>.dlq}.
 */
@Component
public class NotificationEventListener {

  private static final Logger LOG = LoggerFactory.getLogger(NotificationEventListener.class);

  private final ObjectMapper objectMapper;
  private final AlertConsumerService alertConsumerService;
  private final ProjectionSyncService projectionSyncService;

  public NotificationEventListener(
      ObjectMapper objectMapper,
      AlertConsumerService alertConsumerService,
      ProjectionSyncService projectionSyncService) {
    this.objectMapper = objectMapper;
    this.alertConsumerService = alertConsumerService;
    this.projectionSyncService = projectionSyncService;
  }

  @RabbitListener(queues = AmqpConfig.THRESHOLD_BREACHED_QUEUE)
  public void onThresholdBreached(Message message) {
    handle(
        message,
        ThresholdBreachedEvent.EVENT_TYPE,
        ThresholdBreachedEvent::from,
        ThresholdBreachedEvent::correlationId,
        alertConsumerService::handleThresholdBreached);
  }

  @RabbitListener(queues = AmqpConfig.THRESHOLD_RECOVERED_QUEUE)
  public void onThresholdRecovered(Message message) {
    handle(
        message,
        ThresholdRecoveredEvent.EVENT_TYPE,
        ThresholdRecoveredEvent::from,
        ThresholdRecoveredEvent::correlationId,
        alertConsumerService::handleThresholdRecovered);
  }

  @RabbitListener(queues = AmqpConfig.DEVICE_OFFLINE_QUEUE)
  public void onDeviceOffline(Message message) {
    handle(
        message,
        DeviceOfflineEvent.EVENT_TYPE,
        DeviceOfflineEvent::from,
        DeviceOfflineEvent::correlationId,
        alertConsumerService::handleDeviceOffline);
  }

  @RabbitListener(queues = AmqpConfig.POND_PROFILE_QUEUE)
  public void onPondProfileUpdated(Message message) {
    handle(
        message,
        PondNotificationProfileUpdatedEvent.EVENT_TYPE,
        PondNotificationProfileUpdatedEvent::from,
        PondNotificationProfileUpdatedEvent::correlationId,
        projectionSyncService::handlePondProfileUpdated);
  }

  @RabbitListener(queues = AmqpConfig.USER_CONTACT_QUEUE)
  public void onUserContactUpdated(Message message) {
    handle(
        message,
        UserContactUpdatedEvent.EVENT_TYPE,
        UserContactUpdatedEvent::from,
        UserContactUpdatedEvent::correlationId,
        projectionSyncService::handleUserContactUpdated);
  }

  @RabbitListener(queues = AmqpConfig.SENSOR_MASK_CHANGED_QUEUE)
  public void onSensorMaskChanged(Message message) {
    handle(
        message,
        SensorMaskChangedEvent.EVENT_TYPE,
        SensorMaskChangedEvent::from,
        SensorMaskChangedEvent::correlationId,
        alertConsumerService::handleSensorMaskChanged);
  }

  private <T> void handle(
      Message message,
      String expectedEventType,
      Function<JsonNode, T> parser,
      Function<T, String> correlationExtractor,
      Consumer<T> consumer) {
    byte[] body = message == null ? null : message.getBody();
    if (body == null || body.length == 0) {
      LOG.warn("Từ chối sự kiện {} rỗng và chuyển vào DLQ", expectedEventType);
      throw new AmqpRejectAndDontRequeueException("Payload sự kiện rỗng");
    }
    T event;
    try {
      JsonNode root =
          objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
      event = parser.apply(root);
    } catch (IOException ex) {
      LOG.warn("Từ chối sự kiện {} sai JSON và chuyển vào DLQ", expectedEventType);
      throw new AmqpRejectAndDontRequeueException("Payload không phải JSON hợp lệ", ex);
    } catch (IllegalArgumentException ex) {
      LOG.warn(
          "Từ chối sự kiện {} sai lược đồ ({}) và chuyển vào DLQ",
          expectedEventType,
          ex.getMessage());
      throw new AmqpRejectAndDontRequeueException(ex.getMessage(), ex);
    }
    String previous = MDC.get(CorrelationIdContext.MDC_KEY);
    MDC.put(CorrelationIdContext.MDC_KEY, correlationExtractor.apply(event));
    try {
      consumer.accept(event);
    } finally {
      if (previous == null) {
        MDC.remove(CorrelationIdContext.MDC_KEY);
      } else {
        MDC.put(CorrelationIdContext.MDC_KEY, previous);
      }
    }
  }
}
