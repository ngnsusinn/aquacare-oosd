package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.application.NotifyChannelJson;
import com.aquacare.pondconfig.application.PondDetails;
import com.aquacare.pondconfig.application.SensorPatchResult;
import com.aquacare.pondconfig.domain.Pond;
import com.aquacare.pondconfig.domain.SensorChannelConfig;
import com.aquacare.pondconfig.domain.ThresholdRule;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Maps internal pond details to OpenAPI PondResponse DTOs (OOP-25, OOP-54).
 *
 * <p>Camera streaming notes:
 * <ul>
 *   <li>Only the Admin-issued {@code cameraCode} binding is exposed on pond profiles; raw RTSP
 *       credentials and internal stream URLs are never persisted or returned.
 *   <li>Short-lived customer viewing tokens are issued via
 *       {@code POST /api/v1/ponds/{pondId}/camera/token} in a dedicated task.
 * </ul>
 */
@Component
public class PondMapper {

  private final ObjectMapper objectMapper;

  public PondMapper(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  public PondResponse toResponse(PondDetails details) {
    Pond pond = details.pond();
    List<SensorChannelConfigResponse> sensors =
        details.sensors().stream().map(this::toSensorResponse).toList();
    return new PondResponse(
        pond.getId(),
        pond.getPondName(),
        pond.getPondType(),
        pond.getDeviceMac(),
        pond.getCameraCode(),
        sensors,
        details.layout().stream()
            .map(c -> new WidgetCardResponse(
                c.id(), c.widgetType(), c.targetCode(), c.x(), c.y(), c.w(), c.h()))
            .toList());
  }

  public SensorChannelConfigResponse toSensorResponse(SensorChannelConfig config) {
    ThresholdRule rule = config.getThreshold();
    return new SensorChannelConfigResponse(
        config.getChannelCode(),
        config.isHidden(),
        config.isSamplingEnabled(),
        config.getSyncStatus(),
        new ThresholdRuleResponse(rule.getMin(), rule.getMax(), rule.getHoldSeconds()),
        NotifyChannelJson.decode(objectMapper, config.getNotifyChannelsJson()));
  }

  public SensorChannelConfigResponse toSensorResponse(SensorPatchResult result) {
    return new SensorChannelConfigResponse(
        result.channel(),
        result.hidden(),
        result.enabled(),
        result.status(),
        new ThresholdRuleResponse(result.min(), result.max(), result.holdSeconds()),
        result.notifyChannels());
  }
}
