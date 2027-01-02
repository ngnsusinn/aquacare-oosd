package com.aquacare.notification.application;

import com.aquacare.notification.domain.AlertRecord;
import com.aquacare.notification.domain.AlertSeverity;
import com.aquacare.notification.domain.PondNotificationProjection;
import com.aquacare.notification.infrastructure.AlertRepository;
import com.aquacare.notification.infrastructure.ProjectionRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Query and read-state service for {@code /api/v1/alerts} with strict ownership checks. */
@Service
public class AlertQueryService {

  private final AlertRepository alertRepository;
  private final ProjectionRepository projectionRepository;
  private final Clock clock;

  public AlertQueryService(
      AlertRepository alertRepository, ProjectionRepository projectionRepository, Clock clock) {
    this.alertRepository = alertRepository;
    this.projectionRepository = projectionRepository;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public List<AlertRecord> listAlerts(
      UUID userId,
      UUID pondId,
      Instant fromInclusive,
      Instant toExclusive,
      AlertSeverity severity,
      Boolean isRead) {
    if (fromInclusive != null && toExclusive != null && !fromInclusive.isBefore(toExclusive)) {
      throw new NotificationApiException(
          422, "INVALID_TIME_RANGE", "Thời điểm from phải nhỏ hơn to.");
    }
    if (pondId != null) {
      verifyPondAccess(pondId, userId);
    }
    return alertRepository.findAlerts(userId, pondId, fromInclusive, toExclusive, severity, isRead);
  }

  @Transactional
  public AlertRecord markRead(UUID alertId, UUID userId) {
    AlertRecord existing =
        alertRepository
            .findAlertById(alertId)
            .orElseThrow(
                () ->
                    new NotificationApiException(
                        404, "ALERT_NOT_FOUND", "Không tìm thấy cảnh báo yêu cầu."));
    if (!existing.ownerUserId().equals(userId)) {
      throw new NotificationApiException(
          403, "FORBIDDEN", "Bạn không có quyền truy cập cảnh báo này.");
    }
    if (existing.isRead()) {
      return existing;
    }
    return alertRepository.markRead(alertId, clock.instant()).orElse(existing);
  }

  @Transactional
  public int markAllRead(UUID userId, UUID pondId) {
    if (pondId != null) {
      verifyPondAccess(pondId, userId);
    }
    return alertRepository.markAllRead(userId, pondId, clock.instant());
  }

  private void verifyPondAccess(UUID pondId, UUID userId) {
    Optional<PondNotificationProjection> pond = projectionRepository.findPond(pondId);
    if (pond.isEmpty() || pond.get().deleted()) {
      throw new NotificationApiException(404, "POND_NOT_FOUND", "Không tìm thấy ao nuôi yêu cầu.");
    }
    if (!pond.get().ownerUserId().equals(userId)) {
      throw new NotificationApiException(
          403, "FORBIDDEN", "Bạn không có quyền xem cảnh báo của ao này.");
    }
  }
}
