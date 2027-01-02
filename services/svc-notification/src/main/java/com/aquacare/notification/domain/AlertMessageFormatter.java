package com.aquacare.notification.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Formats Vietnamese alert messages containing the incident timestamp ({@code eventOccurredAt} in
 * UTC+7) and actionable inspection hints per event type (FR-MON-002, r5121719735).
 */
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
      AlertSeverity severity,
      Instant occurredAt) {
    return formatBreachedInternal(
        null, pondName, channel, value, min, max, severity, occurredAt);
  }

  public static String formatBreachedReminder(
      int reminderNumber,
      String pondName,
      SensorChannel channel,
      double value,
      double min,
      double max,
      AlertSeverity severity,
      Instant occurredAt) {
    return formatBreachedInternal(
        reminderNumber, pondName, channel, value, min, max, severity, occurredAt);
  }

  public static String formatRecovered(
      String pondName, SensorChannel channel, double value, Instant occurredAt) {
    String unitSuffix = channel.unit().isEmpty() ? "" : " " + channel.unit();
    return String.format(
        "[Phục hồi] Ao \"%s\": %s đã trở về ngưỡng an toàn (%s%s). "
            + "Thời điểm sự cố: %s (GMT+7). "
            + "Gợi ý kiểm tra: Tiếp tục theo dõi chỉ số và xác nhận cảm biến ổn định.",
        pondName,
        channel.displayName(),
        formatNumber(value),
        unitSuffix,
        TIME_FMT.format(occurredAt));
  }

  public static String formatDeviceOffline(
      String pondName, String deviceMac, Instant lastHeartbeatAt, Instant occurredAt) {
    return String.format(
        "[Nguy hiểm] Ao \"%s\": bo mạch %s mất kết nối (tín hiệu cuối lúc %s GMT+7). "
            + "Thời điểm sự cố: %s (GMT+7). "
            + "Gợi ý kiểm tra: Kiểm tra nguồn điện, kết nối WiFi/MQTT và ăng-ten của bo mạch.",
        pondName,
        deviceMac,
        TIME_FMT.format(lastHeartbeatAt),
        TIME_FMT.format(occurredAt));
  }

  private static String formatBreachedInternal(
      Integer reminderNumber,
      String pondName,
      SensorChannel channel,
      double value,
      double min,
      double max,
      AlertSeverity severity,
      Instant occurredAt) {
    String unitSuffix = channel.unit().isEmpty() ? "" : " " + channel.unit();
    boolean belowMin = value < min;
    String direction = belowMin ? "thấp hơn" : "cao hơn";
    BigDecimal pct = AlertSeverityCalculator.deviationPercent(value, min, max);
    String levelLabel = severity == AlertSeverity.CRITICAL ? "Nguy hiểm" : "Cảnh báo";
    String prefix =
        reminderNumber == null
            ? "[" + levelLabel + "]"
            : "[Nhắc lại lần " + reminderNumber + "][" + levelLabel + "]";
    return String.format(
        "%s Ao \"%s\": %s đạt %s%s (%s ngưỡng %s–%s%s, lệch %s%%). "
            + "Thời điểm sự cố: %s (GMT+7). "
            + "Gợi ý kiểm tra: %s",
        prefix,
        pondName,
        channel.displayName(),
        formatNumber(value),
        unitSuffix,
        direction,
        formatNumber(min),
        formatNumber(max),
        unitSuffix,
        pct.stripTrailingZeros().toPlainString(),
        TIME_FMT.format(occurredAt),
        inspectionHint(channel, belowMin));
  }

  private static String inspectionHint(SensorChannel channel, boolean belowMin) {
    return switch (channel) {
      case PH ->
          belowMin
              ? "Kiểm tra đầu dò pH, độ kiềm (KH) và cân nhắc tăng pH an toàn."
              : "Kiểm tra đầu dò pH, mật độ tảo và thay một phần nước hoặc giảm pH.";
      case TDS ->
          belowMin
              ? "Kiểm tra đầu dò TDS và bổ sung khoáng chất cần thiết cho ao."
              : "Kiểm tra cặn bẩn/thức ăn thừa, bộ lọc và thay một phần nước sạch.";
      case TEMP ->
          belowMin
              ? "Kiểm tra đầu dò nhiệt độ, thiết bị sưởi và che chắn gió lạnh."
              : "Kiểm tra đầu dò nhiệt độ, bật quạt/sục khí và che nắng hoặc bổ sung nước mát.";
      case LEVEL ->
          belowMin
              ? "Kiểm tra rò rỉ, phao/bơm cấp nước và bổ sung nước vào ao."
              : "Kiểm tra đường xả tràn, bơm thoát nước và lượng nước cấp vào ao.";
      default -> "Kiểm tra thiết bị đo và điều kiện thực tế tại ao.";
    };
  }

  private static String formatNumber(double value) {
    return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
  }
}
