package com.aquacare.iotdevice.domain;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Một mục lịch hẹn giờ rơ-le theo giờ Việt Nam (UTC+07:00) dùng cho {@code RelayScheduleChanged}
 * và lệnh MQTT {@code SET_RELAY_SCHEDULE} (contracts/asyncapi.yaml, V-44).
 */
public record RelayScheduleEntry(String startTime, int durationSeconds, List<Integer> daysOfWeek) {

  private static final Pattern TIME_PATTERN = Pattern.compile("^([01][0-9]|2[0-3]):[0-5][0-9]$");
  public static final int MAX_DURATION_SECONDS = 86_400;

  public RelayScheduleEntry {
    if (startTime == null || !TIME_PATTERN.matcher(startTime).matches()) {
      throw new IllegalArgumentException("startTime sai định dạng HH:mm");
    }
    if (durationSeconds < 1 || durationSeconds > MAX_DURATION_SECONDS) {
      throw new IllegalArgumentException("durationSeconds phải từ 1 đến 86400");
    }
    if (daysOfWeek == null || daysOfWeek.isEmpty()) {
      throw new IllegalArgumentException("daysOfWeek không được rỗng");
    }
    Set<Integer> seen = new HashSet<>();
    for (Integer day : daysOfWeek) {
      if (day == null || day < 1 || day > 7 || !seen.add(day)) {
        throw new IllegalArgumentException("daysOfWeek phải gồm các số duy nhất từ 1 đến 7");
      }
    }
    daysOfWeek = daysOfWeek.stream().sorted().toList();
  }
}
