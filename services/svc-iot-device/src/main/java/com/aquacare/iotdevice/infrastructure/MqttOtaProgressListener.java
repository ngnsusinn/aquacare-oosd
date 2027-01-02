package com.aquacare.iotdevice.infrastructure;

import com.aquacare.common.web.CorrelationIdContext;
import com.aquacare.iotdevice.application.OtaService;
import com.aquacare.iotdevice.domain.OtaProgressPayload;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.MessageHeaders;
import org.springframework.stereotype.Component;

/**
 * Consumer MQTT lắng nghe {@code aquacare/nodes/{mac}/ota-progress} (QoS 1), kiểm tra payload
 * {@code MqttOtaProgress} và chuyển cho {@link OtaService} (OOP-57).
 */
@Component
public class MqttOtaProgressListener {

  private static final Logger LOG = LoggerFactory.getLogger(MqttOtaProgressListener.class);
  private static final Pattern TOPIC = Pattern.compile("aquacare/nodes/([0-9A-F]{12})/ota-progress");

  private final ObjectMapper json;
  private final OtaService otaService;

  public MqttOtaProgressListener(ObjectMapper json, OtaService otaService) {
    this.json = json;
    this.otaService = otaService;
  }

  public void onMessage(MessageHeaders headers, byte[] payload) {
    String topic = headers.get(MqttHeaders.RECEIVED_TOPIC, String.class);
    Matcher matcher = TOPIC.matcher(topic == null ? "" : topic);
    if (!matcher.matches()) {
      LOG.warn("Bỏ ota-progress trên topic không hợp lệ: {}", topic);
      return;
    }
    String mac = matcher.group(1);
    OtaProgressPayload progress;
    try {
      progress =
          OtaProgressPayload.from(
              json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(payload));
    } catch (IOException ex) {
      LOG.warn("Bỏ ota-progress sai định dạng từ MAC {}: payload không phải JSON hợp lệ", mac);
      return;
    } catch (IllegalArgumentException ex) {
      LOG.warn("Bỏ ota-progress sai định dạng từ MAC {}: {}", mac, ex.getMessage());
      return;
    }

    String previous = MDC.get(CorrelationIdContext.MDC_KEY);
    MDC.put(CorrelationIdContext.MDC_KEY, progress.jobId().toString());
    try {
      otaService.handleProgress(mac, progress);
    } catch (DataAccessException ex) {
      LOG.error(
          "Lỗi CSDL khi xử lý ota-progress jobId={} từ MAC {}: {}",
          progress.jobId(),
          mac,
          ex.getMessage());
      throw ex;
    } finally {
      if (previous == null) {
        MDC.remove(CorrelationIdContext.MDC_KEY);
      } else {
        MDC.put(CorrelationIdContext.MDC_KEY, previous);
      }
    }
  }
}
