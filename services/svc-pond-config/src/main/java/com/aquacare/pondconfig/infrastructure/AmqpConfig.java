package com.aquacare.pondconfig.infrastructure;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ exchange declaration aligned with infra/rabbitmq/definitions.json (aquacare.events).
 */
@Configuration
@EnableConfigurationProperties(OutboxProperties.class)
public class AmqpConfig {

  static final String MASK_APPLIED = "device.sensor-mask.applied";
  static final String MASK_QUEUE = "svc-pond-config." + MASK_APPLIED;

  @Bean
  Queue maskAppliedDeadLetters() {
    return QueueBuilder.durable(MASK_QUEUE + ".dlq").build();
  }

  @Bean
  Queue maskAppliedQueue() {
    return QueueBuilder.durable(MASK_QUEUE)
        .deadLetterExchange("")
        .deadLetterRoutingKey(MASK_QUEUE + ".dlq")
        .build();
  }

  @Bean
  Binding maskAppliedBinding(
      @Qualifier("maskAppliedQueue") Queue queue, TopicExchange exchange) {
    return BindingBuilder.bind(queue).to(exchange).with(MASK_APPLIED);
  }

  @Bean
  TopicExchange aquacareEventsExchange(OutboxProperties properties) {
    return new TopicExchange(properties.exchange(), true, false);
  }
}
