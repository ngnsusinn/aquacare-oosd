package com.aquacare.notification.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Formats concise Vietnamese alert messages displaying timestamps in UTC+7. */
public final class AlertMessageFormatter {

  private static final ZoneId VIETNAM_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
  private static final DateTimeFormatter TIME_FMT =
      DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy").withZone(VIETNAM_ZONE);

  private AlertMessageFormatter() {}

  public static String formatBreached(
      String pondName,
      SensorChannel channel,
      double value,
      double min,
      double max,
      AlertSeverity severity) {
    String unitSuffix = channel.unit().isEmpty() ? "" : " " + channel.unit();
    String direction = value < min ? "thấp hơn" : "cao hơn";
    BigDecimal pct = AlertSeverityCalculator.deviationPercent(value, min, max);
    String levelLabel = severity == AlertSeverity.CRITICAL ? "Nguy hiểm" : "Cảnh báo";
    return String.format(
        "[%s] Ao \"%s\": %s đạt %s%s (%s ngưỡng %s–%s%s, lệch %s%%).",
        levelLabel,
        pondName,
        channel.displayName(),
        formatNumber(value),
        unitSuffix,
        direction,
        formatNumber(min),
        formatNumber(max),
        unitSuffix,
        pct.stripTrailingZeros().toPlainString());
  }

  public static String formatRecovered(String pondName, SensorChannel channel, double value) {
    String unitSuffix = channel.unit().isEmpty() ? "" : " " + channel.unit();
    return String.format(
        "[Phục hồi] Ao \"%s\": %s đã trở về ngưỡng an toàn (%s%s).",
        pondName, channel.displayName(), formatNumber(value), unitSuffix);
  }

  public static String formatDeviceOffline(
      String pondName, String deviceMac, Instant lastHeartbeatAt) {
    return String.format(
        "[Nguy hiểm] Ao \"%s\": bo mạch %s mất kết nối (tín hiệu cuối lúc %s GMT+7).",
        pondName, deviceMac, TIME_FMT.format(lastHeartbeatAt));
  }

  private static String formatNumber(double value) {
    return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
  }
}
