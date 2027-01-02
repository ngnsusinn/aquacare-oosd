package com.aquacare.notification.infrastructure;

import com.aquacare.notification.application.AlertLiveHub;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Keeps alert WebSocket connections alive across Kong ({@code read_timeout: 60000}). */
@Component
public class WsKeepaliveScheduler {

  private static final Logger LOG = LoggerFactory.getLogger(WsKeepaliveScheduler.class);

  private final AlertLiveHub liveHub;
  private final NotificationProperties properties;

  public WsKeepaliveScheduler(AlertLiveHub liveHub, NotificationProperties properties) {
    this.liveHub = liveHub;
    this.properties = properties;
  }

  @Scheduled(fixedDelayString = "${aquacare.ws.keepalive-check-interval-ms:5000}")
  public void sendKeepalivePings() {
    try {
      liveHub.sendKeepalivePings(Duration.ofMillis(properties.ws().keepaliveIntervalMs()));
    } catch (RuntimeException ex) {
      LOG.warn("Lỗi gửi WebSocket keepalive cảnh báo: {}", ex.getMessage());
    }
  }
}
