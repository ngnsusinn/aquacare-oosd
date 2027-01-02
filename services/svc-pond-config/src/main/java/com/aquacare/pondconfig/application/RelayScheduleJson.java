package com.aquacare.pondconfig.application;

import com.aquacare.pondconfig.domain.RelaySchedule;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

/**
 * JSONB codec for {@code pond_config_schema.actuator_configs.timer_schedules}.
 */
public final class RelayScheduleJson {

  private static final TypeReference<List<RelaySchedule>> LIST_TYPE = new TypeReference<>() {};

  private RelayScheduleJson() {}

  public static String encode(ObjectMapper mapper, List<RelaySchedule> schedules) {
    try {
      return mapper.writeValueAsString(schedules == null ? List.of() : schedules);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Không tuần tự hóa được danh sách lịch rơ-le", ex);
    }
  }

  public static List<RelaySchedule> decode(ObjectMapper mapper, String json) {
    if (json == null || json.isBlank()) {
      return List.of();
    }
    try {
      List<RelaySchedule> decoded = mapper.readValue(json, LIST_TYPE);
      return decoded == null ? List.of() : List.copyOf(decoded);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Dữ liệu timer_schedules trong CSDL không hợp lệ", ex);
    }
  }
}
