package com.aquacare.iotdevice.live;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * Observer: giữ các kết nối WebSocket theo ao và đẩy số đo mới tới tất cả kết nối đang xem ao đó.
 */
@Component
public class LiveTelemetryHub {

  private static final Logger LOG = LoggerFactory.getLogger(LiveTelemetryHub.class);

  private final Map<UUID, Set<WebSocketSession>> sessionsByPond = new ConcurrentHashMap<>();
  private final ObjectMapper json;

  public LiveTelemetryHub(ObjectMapper json) {
    this.json = json;
  }

  public void subscribe(UUID pondId, WebSocketSession socket) {
    sessionsByPond.compute(
        pondId,
        (id, sockets) -> {
          Set<WebSocketSession> members = sockets == null ? ConcurrentHashMap.newKeySet() : sockets;
          members.add(socket);
          return members;
        });
  }

  public void unsubscribe(UUID pondId, WebSocketSession socket) {
    sessionsByPond.computeIfPresent(
        pondId,
        (id, sockets) -> {
          sockets.remove(socket);
          return sockets.isEmpty() ? null : sockets;
        });
  }

  public void publish(UUID pondId, Object payload) {
    Set<WebSocketSession> sockets = sessionsByPond.get(pondId);
    if (sockets == null || sockets.isEmpty()) {
      return;
    }
    TextMessage message;
    try {
      message = new TextMessage(json.writeValueAsString(payload));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Không chuyển được số đo sang JSON", e);
    }
    for (WebSocketSession socket : sockets) {
      try {
        socket.sendMessage(message);
      } catch (IOException | RuntimeException e) {
        // Client chậm hoặc đã ngắt: bỏ kết nối đó, không ảnh hưởng client khác và luồng nhận MQTT.
        LOG.debug("Bỏ kết nối WebSocket {} của ao {}: {}", socket.getId(), pondId, e.getMessage());
        unsubscribe(pondId, socket);
      }
    }
  }
}
