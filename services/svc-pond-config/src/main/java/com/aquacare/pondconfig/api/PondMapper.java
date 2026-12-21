package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.application.PondDetails;
import com.aquacare.pondconfig.domain.Pond;
import com.aquacare.pondconfig.domain.SensorChannelConfig;
import com.aquacare.pondconfig.domain.ThresholdRule;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Maps internal pond details to OpenAPI PondResponse DTOs.
 */
@Component
public class PondMapper {

  public PondResponse toResponse(PondDetails details) {
    Pond pond = details.pond();
    List<SensorChannelConfigResponse> sensors =
        details.sensors().stream().map(this::toSensorResponse).toList();
    return new PondResponse(
        pond.getId(),
        pond.getPondName(),
        pond.getPondType(),
        pond.getDeviceMac(),
        sensors,
        List.of());
  }

  private SensorChannelConfigResponse toSensorResponse(SensorChannelConfig config) {
    ThresholdRule rule = config.getThreshold();
    return new SensorChannelConfigResponse(
        config.getChannelCode(),
        config.isHidden(),
        config.isSamplingEnabled(),
        config.getSyncStatus(),
        new ThresholdRuleResponse(rule.getMin(), rule.getMax(), rule.getHoldSeconds()));
  }
}
