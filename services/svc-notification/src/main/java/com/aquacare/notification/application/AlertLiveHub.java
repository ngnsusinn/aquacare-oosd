package com.aquacare.notification.application;

import com.aquacare.notification.domain.AlertRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * Observer hub maintaining authenticated WebSocket sessions per {@code userId}, tracking each
 * session's JWT {@code expiresAt} so expired sessions are closed with {@code 1008} and never
 * receive further alerts (OOP-84, AsyncAPI {@code /ws/v1/alerts/live}, r5121719733).
 */
@Component
public class AlertLiveHub {

  private static final Logger LOG = LoggerFactory.getLogger(AlertLiveHub.class);
  private static final CloseStatus JWT_EXPIRED_STATUS =
      CloseStatus.POLICY_VIOLATION.withReason("JWT đã hết hạn, vui lòng xác thực lại");

  private final ObjectMapper objectMapper;
  private final Clock clock;
  private final ConcurrentHashMap<UUID, Set<SessionSlot>> sessionsByUser =
      new ConcurrentHashMap<>();

  public AlertLiveHub(ObjectMapper objectMapper, Clock clock) {
    this.objectMapper = objectMapper;
    this.clock = clock;
  }

  public SessionSlot register(UUID userId, WebSocketSession session, Instant jwtExpiresAt) {
    SessionSlot slot = new SessionSlot(userId, session, jwtExpiresAt, clock.instant());
    sessionsByUser.computeIfAbsent(userId, ignored -> ConcurrentHashMap.newKeySet()).add(slot);
    return slot;
  }

  public void unregister(SessionSlot slot) {
    if (slot == null) {
      return;
    }
    sessionsByUser.computeIfPresent(
        slot.userId,
        (userId, set) -> {
          set.remove(slot);
          return set.isEmpty() ? null : set;
        });
  }

  /** Closes and removes a session slot if its JWT has expired as of {@code now}. */
  public void closeIfExpired(SessionSlot slot) {
    if (slot == null) {
      return;
    }
    if (slot.isExpired(clock.instant())) {
      slot.closeExpired();
      unregister(slot);
    }
  }

  /**
   * Pushes an alert event to all currently open, non-expired WebSocket sessions belonging to {@code
   * userId}. Returns the number of sessions that received the payload.
   */
  public int broadcastToUser(UUID userId, AlertRecord alert) {
    Set<SessionSlot> slots = sessionsByUser.get(userId);
    if (slots == null || slots.isEmpty()) {
      return 0;
    }
    Instant now = clock.instant();
    String json = encodeWsAlert(alert);
    TextMessage message = new TextMessage(json);
    int delivered = 0;
    for (SessionSlot slot : slots) {
      if (slot.isExpired(now)) {
        slot.closeExpired();
        unregister(slot);
        continue;
      }
      if (slot.send(message, now)) {
        delivered++;
      } else {
        unregister(slot);
      }
    }
    return delivered;
  }

  public void sendKeepalivePings(Duration interval) {
    Instant now = clock.instant();
    Instant cutoff = now.minus(interval);
    PingMessage ping = new PingMessage();
    sessionsByUser.forEach(
        (userId, slots) -> {
          for (SessionSlot slot : slots) {
            if (slot.isExpired(now)) {
              slot.closeExpired();
              unregister(slot);
              continue;
            }
            if (!slot.pingIfIdle(cutoff, now, ping)) {
              unregister(slot);
            }
          }
        });
  }

  private String encodeWsAlert(AlertRecord alert) {
    Map<String, Object> alertBody = new LinkedHashMap<>();
    alertBody.put("id", alert.id().toString());
    alertBody.put("pondId", alert.pondId().toString());
    alertBody.put("pondName", alert.pondName());
    alertBody.put("source", alert.source().name());
    alertBody.put("eventType", alert.eventType().name());
    alertBody.put("channel", alert.channel() == null ? null : alert.channel().name());
    alertBody.put("severity", alert.severity().name());
    alertBody.put("message", alert.message());
    alertBody.put("triggeredAt", alert.triggeredAt().toString());
    alertBody.put("isRead", alert.isRead());
    alertBody.put("readAt", alert.readAt() == null ? null : alert.readAt().toString());

    Map<String, Object> envelope = new LinkedHashMap<>();
    envelope.put("type", "alert");
    envelope.put("alert", alertBody);
    try {
      return objectMapper.writeValueAsString(envelope);
    } catch (JsonProcessingException ex) {
      throw new IllegalStateException("Không thể tuần tự hóa bản tin WsAlert", ex);
    }
  }

  /** Thread-safe wrapper serializing writes, expiry closes, and pings on one WebSocket session. */
  public static final class SessionSlot {
    private final UUID userId;
    private final WebSocketSession session;
    private final Instant jwtExpiresAt;
    private volatile Instant lastSentAt;

    SessionSlot(
        UUID userId, WebSocketSession session, Instant jwtExpiresAt, Instant connectedAt) {
      this.userId = userId;
      this.session = session;
      this.jwtExpiresAt = jwtExpiresAt;
      this.lastSentAt = connectedAt;
    }

    public boolean isExpired(Instant now) {
      return !jwtExpiresAt.isAfter(now);
    }

    public Instant jwtExpiresAt() {
      return jwtExpiresAt;
    }

    synchronized boolean send(TextMessage message, Instant now) {
      if (!session.isOpen() || isExpired(now)) {
        return false;
      }
      try {
        session.sendMessage(message);
        lastSentAt = now;
        return true;
      } catch (IOException | IllegalStateException ex) {
        LOG.debug(
            "Closing broken alert WebSocket session for userId={}: {}", userId, ex.getMessage());
        return false;
      }
    }

    synchronized boolean pingIfIdle(Instant cutoff, Instant now, PingMessage ping) {
      if (!session.isOpen() || isExpired(now)) {
        return false;
      }
      if (lastSentAt.isAfter(cutoff)) {
        return true;
      }
      try {
        session.sendMessage(ping);
        lastSentAt = now;
        return true;
      } catch (IOException | IllegalStateException ex) {
        LOG.debug("Alert WebSocket ping failed for userId={}: {}", userId, ex.getMessage());
        return false;
      }
    }

    synchronized void closeExpired() {
      if (!session.isOpen()) {
        return;
      }
      try {
        session.close(JWT_EXPIRED_STATUS);
      } catch (IOException | IllegalStateException ex) {
        LOG.debug("Failed closing expired WebSocket for userId={}: {}", userId, ex.getMessage());
      }
    }
  }
}
