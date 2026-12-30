package com.aquacare.iotdevice.application;

import com.aquacare.iotdevice.domain.SensorChannel;
import com.aquacare.iotdevice.domain.ThresholdProjection;
import com.aquacare.iotdevice.domain.ThresholdProjection.BreachState;
import com.aquacare.iotdevice.infrastructure.DeviceOutboxPublisher;
import com.aquacare.iotdevice.infrastructure.ThresholdProjectionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Đánh giá số đo với bản sao ngưỡng trong {@code threshold_projection} theo chống dao động đối xứng
 * hai chiều ({@code hold_seconds}) và ghi {@code ThresholdBreached} / {@code ThresholdRecovered}
 * vào outbox trong cùng giao dịch lưu telemetry (FR-MON-002, OOP-43).
 */
@Service
public class ThresholdEvaluator {

  private final ThresholdProjectionRepository repository;
  private final DeviceOutboxPublisher outboxPublisher;
  private final Clock clock;

  public ThresholdEvaluator(
      ThresholdProjectionRepository repository,
      DeviceOutboxPublisher outboxPublisher,
      Clock clock) {
    this.repository = repository;
    this.outboxPublisher = outboxPublisher;
    this.clock = clock;
  }

  /**
   * Phải được gọi trong giao dịch hiện hành của {@link TelemetryIngestor}. Duyệt kênh theo thứ tự
   * enum cố định để tránh deadlock khi khóa dòng {@code FOR UPDATE}.
   */
  public void evaluate(UUID pondId, Map<SensorChannel, Double> readings, Instant recordedAt) {
    if (readings.isEmpty()) {
      return;
    }
    Instant now = clock.instant();
    for (SensorChannel channel : SensorChannel.values()) {
      Double value = readings.get(channel);
      if (value == null) {
        continue;
      }
      Optional<ThresholdProjection> maybeProjection = repository.findForUpdate(pondId, channel);
      if (maybeProjection.isEmpty()) {
        continue;
      }
      ThresholdProjection projection = maybeProjection.get();
      EvaluationResult result = evaluateTransition(projection, value, recordedAt);
      if (!result.updated()) {
        continue;
      }
      repository.updateEvaluationState(
          pondId,
          channel,
          result.nextState(),
          result.nextPendingSince(),
          result.evaluatedAt(),
          now);
      if (result.transition() == Transition.BREACHED) {
        outboxPublisher.appendThresholdBreached(
            pondId,
            channel,
            value,
            projection.minThreshold(),
            projection.maxThreshold(),
            result.evaluatedAt());
      } else if (result.transition() == Transition.RECOVERED) {
        outboxPublisher.appendThresholdRecovered(pondId, channel, value, result.evaluatedAt());
      }
    }
  }

  /** Tính chuyển trạng thái thuần để tái dùng và kiểm chứng độc lập với CSDL. */
  static EvaluationResult evaluateTransition(
      ThresholdProjection projection, double value, Instant recordedAt) {
    // Khớp độ chính xác micro giây của TIMESTAMPTZ trong PostgreSQL khi so sánh lastEvaluatedAt.
    Instant at = recordedAt.truncatedTo(ChronoUnit.MICROS);
    if (!projection.canEvaluate()
        || (projection.lastEvaluatedAt() != null && at.isBefore(projection.lastEvaluatedAt()))) {
      return EvaluationResult.ignored();
    }
    boolean outOfRange = value < projection.minThreshold() || value > projection.maxThreshold();
    boolean currentlyBreached = projection.breachState() == BreachState.BREACHED;
    if (outOfRange == currentlyBreached) {
      return new EvaluationResult(true, projection.breachState(), null, at, Transition.NONE);
    }
    Instant pendingSince = projection.pendingSince() != null ? projection.pendingSince() : at;
    Instant triggerAt = pendingSince.plusSeconds(projection.holdSeconds());
    if (at.isBefore(triggerAt)) {
      return new EvaluationResult(
          true, projection.breachState(), pendingSince, at, Transition.NONE);
    }
    return outOfRange
        ? new EvaluationResult(true, BreachState.BREACHED, null, at, Transition.BREACHED)
        : new EvaluationResult(true, BreachState.NORMAL, null, at, Transition.RECOVERED);
  }

  enum Transition {
    NONE,
    BREACHED,
    RECOVERED
  }

  record EvaluationResult(
      boolean updated,
      BreachState nextState,
      Instant nextPendingSince,
      Instant evaluatedAt,
      Transition transition) {

    static EvaluationResult ignored() {
      return new EvaluationResult(false, BreachState.NORMAL, null, null, Transition.NONE);
    }
  }
}
