package com.aquacare.iotdevice.mqtt;

import com.aquacare.iotdevice.telemetry.TelemetryIngestor;
import com.aquacare.iotdevice.telemetry.TelemetryRecord;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.MessageHeaders;
import org.springframework.stereotype.Component;

/**
 * Tách MAC từ topic và kiểm tra payload MqttTelemetry trước khi chuyển cho {@link
 * TelemetryIngestor}.
 */
@Component
public class MqttTelemetryListener {

  private static final Logger LOG = LoggerFactory.getLogger(MqttTelemetryListener.class);
  private static final Pattern TOPIC = Pattern.compile("aquacare/nodes/([0-9A-F]{12})/telemetry");

  private final ObjectMapper json;
  private final TelemetryIngestor ingestor;

  public MqttTelemetryListener(ObjectMapper json, TelemetryIngestor ingestor) {
    this.json = json;
    this.ingestor = ingestor;
  }

  /**
   * Bản tin sai được bỏ qua kèm cảnh báo. Lỗi hạ tầng (ví dụ DB) được ném tiếp để broker gửi lại
   * bản tin.
   */
  void onMessage(MessageHeaders headers, byte[] payload) {
    String topic = headers.get(MqttHeaders.RECEIVED_TOPIC, String.class);
    Matcher matcher = TOPIC.matcher(topic == null ? "" : topic);
    if (!matcher.matches()) {
      LOG.warn("Bỏ telemetry trên topic không hợp lệ: {}", topic);
      return;
    }
    String mac = matcher.group(1);
    TelemetryRecord record;
    try {
      record =
          TelemetryRecord.from(
              json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(payload));
    } catch (IOException e) {
      LOG.warn("Bỏ telemetry sai định dạng từ MAC {}: payload không phải JSON hợp lệ", mac);
      return;
    } catch (IllegalArgumentException e) {
      LOG.warn("Bỏ telemetry sai định dạng từ MAC {}: {}", mac, e.getMessage());
      return;
    }
    ingestor.onTelemetry(mac, record);
  }
}
