package com.aquacare.iotdevice.live;

import java.io.IOException;
import java.net.URI;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * WebSocket /ws/v1/ponds/{pondId}/live. Bản tin đầu tiên client gửi phải là {"type":"auth","token":"<JWT>"},
 * sau đó mới nhận số đo của ao.
 */
@Component
public class LiveTelemetryWebSocketHandler extends TextWebSocketHandler {

    static final String PATH = "/ws/v1/ponds/*/live";
    private static final Pattern POND_PATH = Pattern.compile("/ws/v1/ponds/([^/]+)/live");
    private static final String POND = "pondId";
    private static final String LIVE_SOCKET = "liveSocket";

    private final LiveTelemetryHub hub;
    private final ObjectMapper json;

    public LiveTelemetryWebSocketHandler(LiveTelemetryHub hub, ObjectMapper json) {
        this.hub = hub;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        UUID pondId = pondIdOf(session.getUri());
        if (pondId == null) {
            session.close(CloseStatus.BAD_DATA.withReason("pondId phải là UUID"));
            return;
        }
        session.getAttributes().put(POND, pondId);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        if (session.getAttributes().containsKey(LIVE_SOCKET)) {
            return; // đã xác thực; client không cần gửi gì thêm ở Sprint 1
        }
        if (!isAuthMessage(message.getPayload())) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("bản tin đầu tiên phải là {\"type\":\"auth\",\"token\":...}"));
            return;
        }
        // Gửi từ luồng MQTT: decorator tuần tự hóa việc gửi và cắt client gửi chậm quá 1 giây.
        WebSocketSession live = new ConcurrentWebSocketSessionDecorator(session, 1000, 512 * 1024);
        session.getAttributes().put(LIVE_SOCKET, live);
        hub.subscribe((UUID) session.getAttributes().get(POND), live);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Object live = session.getAttributes().get(LIVE_SOCKET);
        if (live != null) {
            hub.unsubscribe((UUID) session.getAttributes().get(POND), (WebSocketSession) live);
        }
    }

    // shortcut: chỉ kiểm tra có token, chưa kiểm chữ ký JWT và quyền sở hữu ao; bổ sung khi svc-identity phát hành JWT.
    private boolean isAuthMessage(String payload) {
        try {
            JsonNode node = json.readTree(payload);
            return node.path("type").asText().equals("auth") && !node.path("token").asText().isBlank();
        } catch (IOException e) {
            return false;
        }
    }

    private static UUID pondIdOf(URI uri) {
        Matcher matcher = POND_PATH.matcher(uri == null ? "" : uri.getPath());
        if (!matcher.matches()) {
            return null;
        }
        try {
            return UUID.fromString(matcher.group(1));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
