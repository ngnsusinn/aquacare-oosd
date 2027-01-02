package com.aquacare.notification.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Computes alert severity according to V-38 (decided 02/01/2027): deviations strictly greater than
 * 25% of the threshold span ({@code max - min}) are classified as {@link AlertSeverity#CRITICAL}.
 * Uses {@link BigDecimal} so exact 25% boundaries (e.g. 6.8..7.8 with 8.05) never drift.
 */
public final class AlertSeverityCalculator {

  private static final BigDecimal CRITICAL_RATIO = new BigDecimal("0.25");

  private AlertSeverityCalculator() {}

  public static AlertSeverity forThresholdBreach(double value, double min, double max) {
    BigDecimal val = BigDecimal.valueOf(value);
    BigDecimal lo = BigDecimal.valueOf(min);
    BigDecimal hi = BigDecimal.valueOf(max);
    BigDecimal span = hi.subtract(lo);
    if (span.signum() <= 0) {
      return AlertSeverity.CRITICAL;
    }
    BigDecimal deviation = BigDecimal.ZERO;
    if (val.compareTo(lo) < 0) {
      deviation = lo.subtract(val);
    } else if (val.compareTo(hi) > 0) {
      deviation = val.subtract(hi);
    }
    BigDecimal limit = span.multiply(CRITICAL_RATIO);
    return deviation.compareTo(limit) > 0 ? AlertSeverity.CRITICAL : AlertSeverity.WARNING;
  }

  public static BigDecimal deviationPercent(double value, double min, double max) {
    BigDecimal val = BigDecimal.valueOf(value);
    BigDecimal lo = BigDecimal.valueOf(min);
    BigDecimal hi = BigDecimal.valueOf(max);
    BigDecimal span = hi.subtract(lo);
    if (span.signum() <= 0) {
      return BigDecimal.ZERO;
    }
    BigDecimal deviation = BigDecimal.ZERO;
    if (val.compareTo(lo) < 0) {
      deviation = lo.subtract(val);
    } else if (val.compareTo(hi) > 0) {
      deviation = val.subtract(hi);
    }
    return deviation.multiply(BigDecimal.valueOf(100)).divide(span, 1, RoundingMode.HALF_UP);
  }
}
