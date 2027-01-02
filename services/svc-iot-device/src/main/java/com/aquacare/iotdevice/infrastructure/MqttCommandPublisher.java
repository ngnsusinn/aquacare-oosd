package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.domain.RelayCode;
import com.aquacare.iotdevice.domain.RelayScheduleEntry;
import com.aquacare.iotdevice.domain.TargetMcu;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.integration.mqtt.outbound.MqttPahoMessageHandler;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

/**
 * Publisher MQTT QoS 1 duy nhất gửi lệnh xuống {@code aquacare/nodes/{mac}/commands} (SRS
 * FR-DEV-001, FR-POND-003, contracts/asyncapi.yaml).
 */
@Component
public class MqttCommandPublisher {

  private static final Logger LOG = LoggerFactory.getLogger(MqttCommandPublisher.class);

  private final MqttPahoMessageHandler outboundHandler;
  private final ObjectMapper json;

  public MqttCommandPublisher(
      @Qualifier("mqttCommandOutboundHandler") MqttPahoMessageHandler mqttCommandOutboundHandler,
      ObjectMapper json) {
    this.outboundHandler = mqttCommandOutboundHandler;
    this.json = json;
  }

  public void publishRelayCommand(
      String compactMac, String commandId, RelayCode relay, boolean on) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("cmd", "RELAY");
    payload.put("commandId", commandId);
    payload.put("relay", relay.name());
    payload.put("on", on);
    publish(compactMac, payload);
  }

  public void publishSetMaskCommand(String compactMac, String commandId, int adcMask) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("cmd", "SET_MASK");
    payload.put("commandId", commandId);
    payload.put("adcMask", adcMask);
    publish(compactMac, payload);
  }

  public void publishOtaCommand(
      String compactMac,
      String commandId,
      UUID jobId,
      String url,
      String sha256,
      TargetMcu targetMcu,
      String versionTag,
      long sizeBytes,
      Instant expiresAt) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("cmd", "OTA");
    payload.put("commandId", commandId);
    payload.put("jobId", jobId.toString());
    payload.put("url", url);
    payload.put("sha256", sha256);
    payload.put("targetMcu", targetMcu.name());
    payload.put("versionTag", versionTag);
    payload.put("sizeBytes", sizeBytes);
    payload.put("expiresAt", expiresAt.toString());
    publish(compactMac, payload);
  }

  public void publishSetRelayScheduleCommand(
      String compactMac, String commandId, RelayCode relay, List<RelayScheduleEntry> schedules) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("cmd", "SET_RELAY_SCHEDULE");
    payload.put("commandId", commandId);
    payload.put("relay", relay.name());
    payload.put("schedules", schedules == null ? List.of() : schedules);
    publish(compactMac, payload);
  }

  private void publish(String compactMac, Map<String, Object> payload) {
    String topic = "aquacare/nodes/" + compactMac + "/commands";
    String body;
    try {
      body = json.writeValueAsString(payload);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Không tuần tự hóa được payload lệnh MQTT", ex);
    }
    Message<String> message =
        MessageBuilder.withPayload(body)
            .setHeader(MqttHeaders.TOPIC, topic)
            .setHeader(MqttHeaders.QOS, 1)
            .setHeader(MqttHeaders.RETAINED, false)
            .build();
    outboundHandler.handleMessage(message);
    LOG.info("Đã phát lệnh MQTT tới {} (cmd={}, commandId={})", topic, payload.get("cmd"),
        payload.get("commandId"));
  }
}
