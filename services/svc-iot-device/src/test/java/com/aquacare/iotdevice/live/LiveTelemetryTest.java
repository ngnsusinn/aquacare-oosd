package com.aquacare.iotdevice.live;

import static org.mockito.Mockito.any;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.HashMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class LiveTelemetryTest {
  private final ObjectMapper json = new ObjectMapper();
  private final LiveTelemetryHub hub = new LiveTelemetryHub(json);
  private final LiveTelemetryWebSocketHandler handler =
      new LiveTelemetryWebSocketHandler(hub, json);
  private final UUID pond = UUID.randomUUID();
  private final WebSocketSession socket = mock(WebSocketSession.class);

  private void connect(String id) throws Exception {
    when(socket.getUri()).thenReturn(URI.create("/ws/v1/ponds/" + id + "/live"));
    when(socket.getAttributes()).thenReturn(new HashMap<>());
    handler.afterConnectionEstablished(socket);
  }

  @ParameterizedTest
  @ValueSource(strings = {"null", "false", "42", "[]", "{}", "''"})
  void rejectsInvalidToken(String token) throws Exception {
    connect(pond.toString());
    handler.handleMessage(
        socket,
        new TextMessage(("{'type':'auth','token':" + token + "}").replace((char) 39, (char) 34)));
    verify(socket).close(argThat(status -> status.getCode() == 1008));
  }

  @Test
  void rejectsShortUuid() throws Exception {
    connect("1-1-1-1-1");
    verify(socket).close(argThat(status -> status.getCode() == 1007));
  }

  @Test
  void deliversOnlyWhileSubscribedToThisPond() throws Exception {
    connect(pond.toString());
    hub.publish(pond, "before");
    handler.handleMessage(
        socket,
        new TextMessage(
            """
            {"type":"auth","token":"dev"}
            """));
    hub.publish(UUID.randomUUID(), "other");
    hub.publish(pond, "live");
    handler.afterConnectionClosed(socket, CloseStatus.NORMAL);
    hub.publish(pond, "after");
    verify(socket).sendMessage(any(TextMessage.class));
  }
}
