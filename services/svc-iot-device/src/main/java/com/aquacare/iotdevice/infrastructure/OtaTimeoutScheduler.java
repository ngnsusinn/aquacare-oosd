package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.application.OtaService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Tác vụ định kỳ quét các tác vụ OTA quá hạn chờ phản hồi để ghi nhận {@code FAILED/OTA_TIMEOUT}
 * và đẩy trạng thái mới lên WebSocket (FR-DEV-003, OOP-57).
 */
@Component
@ConditionalOnProperty(
    name = "aquacare.ota.timeout-detector-enabled",
    havingValue = "true",
    matchIfMissing = true)
public class OtaTimeoutScheduler {

  private static final Logger LOG = LoggerFactory.getLogger(OtaTimeoutScheduler.class);

  private final OtaService otaService;

  public OtaTimeoutScheduler(OtaService otaService) {
    this.otaService = otaService;
  }

  @Scheduled(fixedDelayString = "${aquacare.ota.timeout-check-interval-ms:5000}")
  public void sweepExpiredOtaJobs() {
    try {
      otaService.processTimedOutJobs();
    } catch (DataAccessException ex) {
      LOG.error("Lỗi CSDL khi kiểm tra tác vụ OTA quá hạn: {}", ex.getMessage());
    }
  }
}
