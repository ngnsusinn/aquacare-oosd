package com.aquacare.notification.api;

import com.aquacare.common.security.AquaCareAuthorizationGuard;
import com.aquacare.common.security.AquaCareRole;
import com.aquacare.common.security.AuthenticatedPrincipal;
import com.aquacare.notification.application.AlertLiveHub;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * WebSocket {@code /ws/v1/alerts/live} pushing real-time alerts to authenticated users. Clients
 * must send {@code {"type":"auth","token":"<JWT>"}} within 10 seconds as the first message.
 * Sessions store JWT {@code expiresAt} and are closed with {@code 1008} upon expiration so clients
 * must re-authenticate before receiving further alerts (r5121719733).
 */
@Component
public class AlertWebSocketHandler extends TextWebSocketHandler {

  static final String PATH = "/ws/v1/alerts/live";
  private static final Logger LOG = LoggerFactory.getLogger(AlertWebSocketHandler.class);
  private static final String AUTH_TIMER = "authTimer";
  private static final String EXPIRY_TIMER = "jwtExpiryTimer";
  private static final String SLOT = "alertSocketSlot";
  private static final long MAX_EXPIRY_SCHEDULE_SECONDS = 86_400L;

  private final ScheduledExecutorService timers =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("alert-ws-timers").factory());
  private final AlertLiveHub hub;
  private final ObjectMapper objectMapper;
  private final JwtDecoder jwtDecoder;
  private final AquaCareAuthorizationGuard authorizationGuard;
  private final Clock clock;

  public AlertWebSocketHandler(
      AlertLiveHub hub,
      ObjectMapper objectMapper,
      JwtDecoder jwtDecoder,
      AquaCareAuthorizationGuard authorizationGuard,
      Clock clock) {
    this.hub = hub;
    this.objectMapper = objectMapper;
    this.jwtDecoder = jwtDecoder;
    this.authorizationGuard = authorizationGuard;
    this.clock = clock;
  }

  @Override
  public void afterConnectionEstablished(WebSocketSession session) {
    session
        .getAttributes()
        .put(AUTH_TIMER, timers.schedule(() -> expireAuth(session), 10, TimeUnit.SECONDS));
  }

  @Override
  protected void handleTextMessage(WebSocketSession session, TextMessage message)
      throws IOException {
    if (session.getAttributes().containsKey(SLOT)) {
      return;
    }
    String token = extractAuthToken(message.getPayload());
    if (token == null) {
      cancelTimer(session, AUTH_TIMER);
      session.close(
          CloseStatus.POLICY_VIOLATION.withReason(
              "Bản tin đầu tiên phải là {\"type\":\"auth\",\"token\":...}"));
      return;
    }
    if (!cancelTimer(session, AUTH_TIMER)) {
      return;
    }
    try {
      Jwt jwt = jwtDecoder.decode(token);
      AuthenticatedPrincipal principal =
          authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER, AquaCareRole.ADMIN);
      Instant expiresAt = jwt.getExpiresAt();
      Instant now = clock.instant();
      if (expiresAt == null || !expiresAt.isAfter(now)) {
        session.close(
            CloseStatus.POLICY_VIOLATION.withReason("JWT thiếu hạn hoặc đã hết hạn"));
        return;
      }
      AlertLiveHub.SessionSlot slot = hub.register(principal.userId(), session, expiresAt);
      session.getAttributes().put(SLOT, slot);
      scheduleExpiryCheck(session, slot, now);
    } catch (JwtException | AuthenticationException | AccessDeniedException ex) {
      LOG.debug("Alert WebSocket authentication rejected: {}", ex.getClass().getSimpleName());
      session.close(CloseStatus.POLICY_VIOLATION.withReason("Xác thực WebSocket thất bại"));
    }
  }

  @Override
  public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
    cancelTimer(session, AUTH_TIMER);
    cancelTimer(session, EXPIRY_TIMER);
    AlertLiveHub.SessionSlot slot =
        (AlertLiveHub.SessionSlot) session.getAttributes().remove(SLOT);
    hub.unregister(slot);
  }

  @PreDestroy
  void shutdown() {
    timers.shutdownNow();
  }

  private void scheduleExpiryCheck(
      WebSocketSession session, AlertLiveHub.SessionSlot slot, Instant now) {
    if (!session.isOpen()) {
      return;
    }
    Duration remaining = Duration.between(now, slot.jwtExpiresAt());
    if (remaining.isNegative() || remaining.isZero()) {
      hub.closeIfExpired(slot);
      return;
    }
    long delayMs =
        remaining.getSeconds() > MAX_EXPIRY_SCHEDULE_SECONDS
            ? TimeUnit.SECONDS.toMillis(MAX_EXPIRY_SCHEDULE_SECONDS)
            : Math.max(1L, remaining.toMillis());
    ScheduledFuture<?> future =
        timers.schedule(
            () -> {
              if (!session.isOpen()) {
                return;
              }
              Instant current = clock.instant();
              if (slot.isExpired(current)) {
                cancelTimer(session, EXPIRY_TIMER);
                hub.closeIfExpired(slot);
              } else {
                scheduleExpiryCheck(session, slot, current);
              }
            },
            delayMs,
            TimeUnit.MILLISECONDS);
    session.getAttributes().put(EXPIRY_TIMER, future);
  }

  private void expireAuth(WebSocketSession session) {
    if (session.getAttributes().remove(AUTH_TIMER) != null) {
      try {
        session.close(CloseStatus.POLICY_VIOLATION.withReason("Auth timeout"));
      } catch (IOException ignored) {
        // Peer already disconnected.
      }
    }
  }

  private boolean cancelTimer(WebSocketSession session, String attr) {
    ScheduledFuture<?> timer = (ScheduledFuture<?>) session.getAttributes().remove(attr);
    if (timer == null) {
      return false;
    }
    timer.cancel(false);
    return true;
  }

  private String extractAuthToken(String payload) {
    try {
      JsonNode root = objectMapper.readTree(payload);
      if (root == null || !root.isObject() || !"auth".equals(root.path("type").textValue())) {
        return null;
      }
      String token = root.path("token").textValue();
      return token == null || token.isBlank() ? null : token.trim();
    } catch (IOException ex) {
      return null;
    }
  }
}
