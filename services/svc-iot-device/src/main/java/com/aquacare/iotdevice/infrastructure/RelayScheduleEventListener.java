package com.aquacare.iotdevice.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import com.aquacare.iotdevice.application.DeviceCommandService;
import com.aquacare.iotdevice.domain.RelayScheduleChangedEvent;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * Consumer RabbitMQ nhận sự kiện {@code pond.relay-schedule.changed} ({@code RelayScheduleChanged})
 * từ {@code svc-pond-config} và chuyển sang lệnh MQTT {@code SET_RELAY_SCHEDULE} (OOP-87).
 */
@Component
public class RelayScheduleEventListener {

  private static final Logger LOG = LoggerFactory.getLogger(RelayScheduleEventListener.class);

  private final ObjectMapper json;
  private final DeviceCommandService deviceCommandService;

  public RelayScheduleEventListener(ObjectMapper json, DeviceCommandService deviceCommandService) {
    this.json = json;
    this.deviceCommandService = deviceCommandService;
  }

  @RabbitListener(queues = AmqpConfig.RELAY_SCHEDULE_CHANGED_QUEUE)
  public void onRelayScheduleChanged(Message message) {
    byte[] body = message == null ? null : message.getBody();
    if (body == null || body.length == 0) {
      LOG.warn("Từ chối sự kiện RelayScheduleChanged rỗng và chuyển vào DLQ");
      throw new AmqpRejectAndDontRequeueException("Payload sự kiện rỗng");
    }
    RelayScheduleChangedEvent event;
    try {
      JsonNode root =
          json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
      event = RelayScheduleChangedEvent.from(root);
    } catch (IOException ex) {
      LOG.warn("Từ chối sự kiện RelayScheduleChanged không phải JSON hợp lệ và chuyển vào DLQ");
      throw new AmqpRejectAndDontRequeueException("Payload không phải JSON hợp lệ", ex);
    } catch (IllegalArgumentException ex) {
      LOG.warn("Từ chối sự kiện RelayScheduleChanged sai lược đồ ({}) và chuyển vào DLQ",
          ex.getMessage());
      throw new AmqpRejectAndDontRequeueException(ex.getMessage(), ex);
    }

    String previous = MDC.get(CorrelationIdContext.MDC_KEY);
    MDC.put(CorrelationIdContext.MDC_KEY, event.correlationId());
    try {
      deviceCommandService.handleRelayScheduleChanged(event);
    } finally {
      if (previous == null) {
        MDC.remove(CorrelationIdContext.MDC_KEY);
      } else {
        MDC.put(CorrelationIdContext.MDC_KEY, previous);
      }
    }
  }
}
