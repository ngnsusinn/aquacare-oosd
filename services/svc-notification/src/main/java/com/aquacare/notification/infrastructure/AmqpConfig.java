package com.aquacare.notification.infrastructure;

import com.aquacare.notification.domain.DeviceOfflineEvent;
import com.aquacare.notification.domain.PondNotificationProfileUpdatedEvent;
import com.aquacare.notification.domain.SensorMaskChangedEvent;
import com.aquacare.notification.domain.ThresholdBreachedEvent;
import com.aquacare.notification.domain.ThresholdRecoveredEvent;
import com.aquacare.notification.domain.UserContactUpdatedEvent;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ topology for {@code svc-notification} with dedicated DLQs named {@code
 * <service>.<event>.dlq} (AsyncAPI 2.6, NFR-REL-004, V-36).
 */
@Configuration
public class AmqpConfig {

  public static final String EVENTS_EXCHANGE = "aquacare.events";
  public static final String DEAD_LETTER_EXCHANGE = "aquacare.dlx";

  public static final String THRESHOLD_BREACHED_QUEUE =
      "svc-notification.device.threshold.breached";
  public static final String THRESHOLD_BREACHED_DLQ =
      "svc-notification.device.threshold.breached.dlq";

  public static final String THRESHOLD_RECOVERED_QUEUE =
      "svc-notification.device.threshold.recovered";
  public static final String THRESHOLD_RECOVERED_DLQ =
      "svc-notification.device.threshold.recovered.dlq";

  public static final String DEVICE_OFFLINE_QUEUE = "svc-notification.device.offline";
  public static final String DEVICE_OFFLINE_DLQ = "svc-notification.device.offline.dlq";

  public static final String POND_PROFILE_QUEUE =
      "svc-notification.pond.notification-profile.updated";
  public static final String POND_PROFILE_DLQ =
      "svc-notification.pond.notification-profile.updated.dlq";

  public static final String USER_CONTACT_QUEUE =
      "svc-notification.identity.user-contact.updated";
  public static final String USER_CONTACT_DLQ =
      "svc-notification.identity.user-contact.updated.dlq";

  public static final String SENSOR_MASK_CHANGED_QUEUE =
      "svc-notification.pond.sensor-mask.changed";
  public static final String SENSOR_MASK_CHANGED_DLQ =
      "svc-notification.pond.sensor-mask.changed.dlq";

  @Bean
  TopicExchange eventsExchange() {
    return new TopicExchange(EVENTS_EXCHANGE, true, false);
  }

  @Bean
  DirectExchange deadLetterExchange() {
    return new DirectExchange(DEAD_LETTER_EXCHANGE, true, false);
  }

  @Bean
  Queue thresholdBreachedQueue() {
    return durableQueueWithDlq(THRESHOLD_BREACHED_QUEUE, THRESHOLD_BREACHED_DLQ);
  }

  @Bean
  Queue thresholdBreachedDlq() {
    return QueueBuilder.durable(THRESHOLD_BREACHED_DLQ).build();
  }

  @Bean
  Binding thresholdBreachedBinding(Queue thresholdBreachedQueue, TopicExchange eventsExchange) {
    return BindingBuilder.bind(thresholdBreachedQueue)
        .to(eventsExchange)
        .with(ThresholdBreachedEvent.ROUTING_KEY);
  }

  @Bean
  Binding thresholdBreachedDlqBinding(
      Queue thresholdBreachedDlq, DirectExchange deadLetterExchange) {
    return BindingBuilder.bind(thresholdBreachedDlq)
        .to(deadLetterExchange)
        .with(THRESHOLD_BREACHED_DLQ);
  }

  @Bean
  Queue thresholdRecoveredQueue() {
    return durableQueueWithDlq(THRESHOLD_RECOVERED_QUEUE, THRESHOLD_RECOVERED_DLQ);
  }

  @Bean
  Queue thresholdRecoveredDlq() {
    return QueueBuilder.durable(THRESHOLD_RECOVERED_DLQ).build();
  }

  @Bean
  Binding thresholdRecoveredBinding(Queue thresholdRecoveredQueue, TopicExchange eventsExchange) {
    return BindingBuilder.bind(thresholdRecoveredQueue)
        .to(eventsExchange)
        .with(ThresholdRecoveredEvent.ROUTING_KEY);
  }

  @Bean
  Binding thresholdRecoveredDlqBinding(
      Queue thresholdRecoveredDlq, DirectExchange deadLetterExchange) {
    return BindingBuilder.bind(thresholdRecoveredDlq)
        .to(deadLetterExchange)
        .with(THRESHOLD_RECOVERED_DLQ);
  }

  @Bean
  Queue deviceOfflineQueue() {
    return durableQueueWithDlq(DEVICE_OFFLINE_QUEUE, DEVICE_OFFLINE_DLQ);
  }

  @Bean
  Queue deviceOfflineDlq() {
    return QueueBuilder.durable(DEVICE_OFFLINE_DLQ).build();
  }

  @Bean
  Binding deviceOfflineBinding(Queue deviceOfflineQueue, TopicExchange eventsExchange) {
    return BindingBuilder.bind(deviceOfflineQueue)
        .to(eventsExchange)
        .with(DeviceOfflineEvent.ROUTING_KEY);
  }

  @Bean
  Binding deviceOfflineDlqBinding(Queue deviceOfflineDlq, DirectExchange deadLetterExchange) {
    return BindingBuilder.bind(deviceOfflineDlq).to(deadLetterExchange).with(DEVICE_OFFLINE_DLQ);
  }

  @Bean
  Queue pondProfileQueue() {
    return durableQueueWithDlq(POND_PROFILE_QUEUE, POND_PROFILE_DLQ);
  }

  @Bean
  Queue pondProfileDlq() {
    return QueueBuilder.durable(POND_PROFILE_DLQ).build();
  }

  @Bean
  Binding pondProfileBinding(Queue pondProfileQueue, TopicExchange eventsExchange) {
    return BindingBuilder.bind(pondProfileQueue)
        .to(eventsExchange)
        .with(PondNotificationProfileUpdatedEvent.ROUTING_KEY);
  }

  @Bean
  Binding pondProfileDlqBinding(Queue pondProfileDlq, DirectExchange deadLetterExchange) {
    return BindingBuilder.bind(pondProfileDlq).to(deadLetterExchange).with(POND_PROFILE_DLQ);
  }

  @Bean
  Queue userContactQueue() {
    return durableQueueWithDlq(USER_CONTACT_QUEUE, USER_CONTACT_DLQ);
  }

  @Bean
  Queue userContactDlq() {
    return QueueBuilder.durable(USER_CONTACT_DLQ).build();
  }

  @Bean
  Binding userContactBinding(Queue userContactQueue, TopicExchange eventsExchange) {
    return BindingBuilder.bind(userContactQueue)
        .to(eventsExchange)
        .with(UserContactUpdatedEvent.ROUTING_KEY);
  }

  @Bean
  Binding userContactDlqBinding(Queue userContactDlq, DirectExchange deadLetterExchange) {
    return BindingBuilder.bind(userContactDlq).to(deadLetterExchange).with(USER_CONTACT_DLQ);
  }

  @Bean
  Queue sensorMaskChangedQueue() {
    return durableQueueWithDlq(SENSOR_MASK_CHANGED_QUEUE, SENSOR_MASK_CHANGED_DLQ);
  }

  @Bean
  Queue sensorMaskChangedDlq() {
    return QueueBuilder.durable(SENSOR_MASK_CHANGED_DLQ).build();
  }

  @Bean
  Binding sensorMaskChangedBinding(Queue sensorMaskChangedQueue, TopicExchange eventsExchange) {
    return BindingBuilder.bind(sensorMaskChangedQueue)
        .to(eventsExchange)
        .with(SensorMaskChangedEvent.ROUTING_KEY);
  }

  @Bean
  Binding sensorMaskChangedDlqBinding(
      Queue sensorMaskChangedDlq, DirectExchange deadLetterExchange) {
    return BindingBuilder.bind(sensorMaskChangedDlq)
        .to(deadLetterExchange)
        .with(SENSOR_MASK_CHANGED_DLQ);
  }

  private static Queue durableQueueWithDlq(String queueName, String dlqName) {
    return QueueBuilder.durable(queueName)
        .withArgument("x-dead-letter-exchange", DEAD_LETTER_EXCHANGE)
        .withArgument("x-dead-letter-routing-key", dlqName)
        .build();
  }

  public static String dlqRoutingKeyFor(String eventRoutingKey) {
    return "svc-notification." + eventRoutingKey + ".dlq";
  }
}
