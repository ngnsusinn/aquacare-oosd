package com.aquacare.pondconfig.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Một khung giờ hẹn chạy bơm hoặc sục khí theo giờ Việt Nam (UTC+07:00), hỗ trợ qua nửa đêm và thời
 * lượng tối đa 86.400 giây (FR-DEV-001, V-44).
 */
public record RelaySchedule(String startTime, int durationSeconds, List<Integer> daysOfWeek) {

  public static final int MIN_DURATION_SECONDS = 1;
  public static final int MAX_DURATION_SECONDS = 86_400;
  public static final int MAX_SCHEDULES_PER_RELAY = 16;
  public static final int DAY_SECONDS = 86_400;
  public static final int WEEK_SECONDS = 7 * DAY_SECONDS;

  private static final Pattern TIME_PATTERN = Pattern.compile("^([01][0-9]|2[0-3]):([0-5][0-9])$");

  public RelaySchedule {
    if (startTime == null || !TIME_PATTERN.matcher(startTime).matches()) {
      throw new IllegalArgumentException("startTime phải có định dạng HH:mm từ 00:00 đến 23:59.");
    }
    if (durationSeconds < MIN_DURATION_SECONDS || durationSeconds > MAX_DURATION_SECONDS) {
      throw new IllegalArgumentException(
          "durationSeconds phải nằm trong khoảng 1 đến 86400 giây.");
    }
    if (daysOfWeek == null || daysOfWeek.isEmpty()) {
      throw new IllegalArgumentException("daysOfWeek phải chọn ít nhất 1 ngày trong tuần (1..7).");
    }
    Set<Integer> seen = new HashSet<>();
    for (Integer day : daysOfWeek) {
      if (day == null || day < 1 || day > 7) {
        throw new IllegalArgumentException("daysOfWeek chỉ chấp nhận số nguyên từ 1 đến 7.");
      }
      if (!seen.add(day)) {
        throw new IllegalArgumentException("daysOfWeek không được chứa ngày bị trùng lặp.");
      }
    }
    daysOfWeek = daysOfWeek.stream().sorted().toList();
  }

  public int startSecondOfDay() {
    Matcher matcher = TIME_PATTERN.matcher(startTime);
    if (!matcher.matches()) {
      throw new IllegalStateException("Invalid startTime: " + startTime);
    }
    int hours = Integer.parseInt(matcher.group(1));
    int minutes = Integer.parseInt(matcher.group(2));
    return hours * 3600 + minutes * 60;
  }

  /**
   * Kiểm tra toàn bộ bảng lịch của một rơ-le không chồng nhau trên vòng tuần 7 ngày (kể cả lịch qua
   * nửa đêm và lịch 86.400 giây liên tiếp theo V-44).
   */
  public static void validateNonOverlapping(List<RelaySchedule> schedules) {
    if (schedules == null) {
      throw new IllegalArgumentException("Danh sách lịch không được null.");
    }
    if (schedules.size() > MAX_SCHEDULES_PER_RELAY) {
      throw new IllegalArgumentException(
          "Mỗi rơ-le chỉ hỗ trợ tối đa " + MAX_SCHEDULES_PER_RELAY + " khung giờ hẹn.");
    }
    List<Interval> intervals = new ArrayList<>();
    for (RelaySchedule schedule : schedules) {
      int offsetOfDay = schedule.startSecondOfDay();
      for (int day : schedule.daysOfWeek()) {
        int start = (day - 1) * DAY_SECONDS + offsetOfDay;
        int end = start + schedule.durationSeconds();
        if (end <= WEEK_SECONDS) {
          intervals.add(new Interval(start, end));
        } else {
          intervals.add(new Interval(start, WEEK_SECONDS));
          intervals.add(new Interval(0, end - WEEK_SECONDS));
        }
      }
    }
    intervals.sort(Comparator.comparingInt(Interval::start).thenComparingInt(Interval::end));
    for (int i = 1; i < intervals.size(); i++) {
      Interval prev = intervals.get(i - 1);
      Interval curr = intervals.get(i);
      if (curr.start() < prev.end()) {
        throw new IllegalArgumentException(
            "Các khung giờ hẹn của cùng một rơ-le không được chồng nhau.");
      }
    }
  }

  private record Interval(int start, int end) {}
}
