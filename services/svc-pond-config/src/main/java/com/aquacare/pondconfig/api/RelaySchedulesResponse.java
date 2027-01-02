package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.domain.RelaySchedule;
import java.util.List;

/**
 * OpenAPI RelaySchedules response DTO (contracts/openapi.yaml).
 */
public record RelaySchedulesResponse(List<RelaySchedule> schedules) {

  public RelaySchedulesResponse {
    schedules = schedules == null ? List.of() : List.copyOf(schedules);
  }
}
