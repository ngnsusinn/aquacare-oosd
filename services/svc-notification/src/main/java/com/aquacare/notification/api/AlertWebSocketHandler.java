package com.aquacare.notification.api;

import com.aquacare.common.security.AquaCareAuthorizationGuard;
import com.aquacare.common.security.AquaCareRole;
import com.aquacare.common.security.AuthenticatedPrincipal;
import com.aquacare.notification.application.AlertLiveHub;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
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
 */
@Component
public class AlertWebSocketHandler extends TextWebSocketHandler {

  static final String PATH = "/ws/v1/alerts/live";
  private static final Logger LOG = LoggerFactory.getLogger(AlertWebSocketHandler.class);
  private static final String AUTH_TIMER = "authTimer";
  private static final String SLOT = "alertSocketSlot";

  private final ScheduledExecutorService timers =
      Executors.newSingleThreadScheduledExecutor(
          Thread.ofPlatform().daemon().name("alert-ws-auth-timer").factory());
  private final AlertLiveHub hub;
  private final ObjectMapper objectMapper;
  private final JwtDecoder jwtDecoder;
  private final AquaCareAuthorizationGuard authorizationGuard;

  public AlertWebSocketHandler(
      AlertLiveHub hub,
      ObjectMapper objectMapper,
      JwtDecoder jwtDecoder,
      AquaCareAuthorizationGuard authorizationGuard) {
    this.hub = hub;
    this.objectMapper = objectMapper;
    this.jwtDecoder = jwtDecoder;
    this.authorizationGuard = authorizationGuard;
  }

  @Override
  public void afterConnectionEstablished(WebSocketSession session) {
    session
        .getAttributes()
        .put(AUTH_TIMER, timers.schedule(() -> expire(session), 10, TimeUnit.SECONDS));
  }

  @Override
  protected void handleTextMessage(WebSocketSession session, TextMessage message)
      throws IOException {
    if (session.getAttributes().containsKey(SLOT)) {
      return;
    }
    String token = extractAuthToken(message.getPayload());
    if (token == null) {
      cancelTimeout(session);
      session.close(
          CloseStatus.POLICY_VIOLATION.withReason(
              "Bản tin đầu tiên phải là {\"type\":\"auth\",\"token\":...}"));
      return;
    }
    if (!cancelTimeout(session)) {
      return;
    }
    try {
      Jwt jwt = jwtDecoder.decode(token);
      AuthenticatedPrincipal principal =
          authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER, AquaCareRole.ADMIN);
      AlertLiveHub.SessionSlot slot = hub.register(principal.userId(), session);
      session.getAttributes().put(SLOT, slot);
    } catch (JwtException | AuthenticationException | AccessDeniedException ex) {
      LOG.debug("Alert WebSocket authentication rejected: {}", ex.getClass().getSimpleName());
      session.close(CloseStatus.POLICY_VIOLATION.withReason("Xác thực WebSocket thất bại"));
    }
  }

  @Override
  public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
    cancelTimeout(session);
    AlertLiveHub.SessionSlot slot =
        (AlertLiveHub.SessionSlot) session.getAttributes().remove(SLOT);
    hub.unregister(slot);
  }

  @PreDestroy
  void shutdown() {
    timers.shutdownNow();
  }

  private void expire(WebSocketSession session) {
    if (session.getAttributes().remove(AUTH_TIMER) != null) {
      try {
        session.close(CloseStatus.POLICY_VIOLATION.withReason("Auth timeout"));
      } catch (IOException ignored) {
        // Peer already disconnected.
      }
    }
  }

  private boolean cancelTimeout(WebSocketSession session) {
    ScheduledFuture<?> timer = (ScheduledFuture<?>) session.getAttributes().remove(AUTH_TIMER);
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
