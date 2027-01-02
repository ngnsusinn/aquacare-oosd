package com.aquacare.pondconfig.infrastructure;

import com.aquacare.pondconfig.domain.MacAddress;
import com.aquacare.pondconfig.domain.PondRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Consume the IoT outbox event after a board has confirmed the ADC mask. */
@Component
public class SensorMaskAppliedListener {

  private final ObjectMapper json;
  private final PondRepository ponds;
  private final SensorChannelConfigRepository sensors;

  public SensorMaskAppliedListener(
      ObjectMapper json, PondRepository ponds, SensorChannelConfigRepository sensors) {
    this.json = json;
    this.ponds = ponds;
    this.sensors = sensors;
  }

  @RabbitListener(queues = AmqpConfig.MASK_QUEUE)
  @Transactional
  public void onMaskApplied(Message message) {
    Applied event = parse(message.getBody());
    // Use the same lock order as changeSensor and MAC rebinding. Database failures
    // must propagate to RabbitMQ so the delivery can be retried after rollback.
    var pond = ponds.findByIdForUpdate(event.pondId());
    if (pond.isEmpty() || !event.mac().equals(pond.get().getDeviceMac())) {
      return;
    }
    for (var sensor : sensors.findByPondId(event.pondId())) {
      sensor.confirmMask(event.mask(), event.appliedAt());
    }
  }

  private record Applied(UUID pondId, String mac, int mask, Instant appliedAt) {}

  private Applied parse(byte[] body) {
    try {
      JsonNode root = json.readTree(body);
      if (root == null || !"SensorMaskApplied".equals(root.path("eventType").textValue())) {
        throw new IllegalArgumentException("Expected SensorMaskApplied");
      }
      String id = root.path("pondId").asText("");
      UUID pondId = UUID.fromString(id);
      String mac = MacAddress.requireValid(root.path("deviceMac").textValue());
      JsonNode mask = root.path("adcMask");
      String command = root.path("commandId").textValue();
      if (!pondId.toString().equalsIgnoreCase(id) || command == null || command.isBlank()
          || !mask.isIntegralNumber() || !mask.canConvertToInt()
          || mask.intValue() < 0 || mask.intValue() > 15) {
        throw new IllegalArgumentException("Invalid SensorMaskApplied fields");
      }
      Instant appliedAt = Instant.parse(root.path("appliedAt").asText(""));
      return new Applied(pondId, mac, mask.intValue(), appliedAt);
    } catch (IOException | IllegalArgumentException | DateTimeParseException ex) {
      throw new AmqpRejectAndDontRequeueException("Invalid SensorMaskApplied", ex);
    }
  }
}
