package com.aquacare.iotdevice.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import com.aquacare.iotdevice.application.DeviceCommandService;
import com.aquacare.iotdevice.domain.MaskChangeCommandEvent;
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
 * Consumer RabbitMQ nhận sự kiện {@code pond.sensor-mask.changed} ({@code SensorMaskChanged}) từ
 * {@code svc-pond-config} để gửi lệnh {@code SET_MASK} xuống bo mạch (OOP-41).
 */
@Component
public class DeviceMaskEventListener {

  private static final Logger LOG = LoggerFactory.getLogger(DeviceMaskEventListener.class);

  private final ObjectMapper json;
  private final DeviceCommandService commandService;

  public DeviceMaskEventListener(ObjectMapper json, DeviceCommandService commandService) {
    this.json = json;
    this.commandService = commandService;
  }

  @RabbitListener(queues = AmqpConfig.MASK_COMMAND_QUEUE)
  public void onSensorMaskChanged(Message message) {
    MaskChangeCommandEvent event = parseEvent(message);
    String previous = MDC.get(CorrelationIdContext.MDC_KEY);
    MDC.put(CorrelationIdContext.MDC_KEY, event.correlationId());
    try {
      commandService.handleSensorMaskChanged(event);
    } finally {
      if (previous == null) {
        MDC.remove(CorrelationIdContext.MDC_KEY);
      } else {
        MDC.put(CorrelationIdContext.MDC_KEY, previous);
      }
    }
  }

  private MaskChangeCommandEvent parseEvent(Message message) {
    byte[] body = message == null ? null : message.getBody();
    if (body == null || body.length == 0) {
      LOG.warn("Từ chối sự kiện SensorMaskChanged rỗng và chuyển vào DLQ");
      throw new AmqpRejectAndDontRequeueException("Payload sự kiện rỗng");
    }
    try {
      JsonNode root =
          json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(body);
      return MaskChangeCommandEvent.from(root);
    } catch (IOException ex) {
      LOG.warn("Từ chối sự kiện SensorMaskChanged không phải JSON hợp lệ và chuyển vào DLQ");
      throw new AmqpRejectAndDontRequeueException("Payload không phải JSON hợp lệ", ex);
    } catch (IllegalArgumentException ex) {
      LOG.warn("Từ chối sự kiện SensorMaskChanged sai lược đồ ({}) và chuyển vào DLQ",
          ex.getMessage());
      throw new AmqpRejectAndDontRequeueException(ex.getMessage(), ex);
    }
  }
}
