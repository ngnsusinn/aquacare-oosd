package com.aquacare.notification.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Minimal HTTP client for the Telegram Bot API (V-42). Because Telegram places the bot token in the
 * request URL path, exceptions and error results MUST NEVER include the request URI, raw body, or
 * token string.
 */
@Component
public class TelegramBotClient {

  private final NotificationProperties.Telegram config;
  private final ObjectMapper objectMapper;
  private final HttpClient httpClient;

  public TelegramBotClient(NotificationProperties properties, ObjectMapper objectMapper) {
    this.config = properties.telegram();
    this.objectMapper = objectMapper;
    this.httpClient =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(config.httpTimeoutMs()))
            .build();
  }

  public boolean isConfigured() {
    return config.configured();
  }

  public SendResult sendMessage(long chatId, String text) {
    if (!config.configured()) {
      return SendResult.failure("TELEGRAM_NOT_CONFIGURED", "Chưa cấu hình TELEGRAM_BOT_TOKEN.");
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("chat_id", chatId);
    body.put("text", text);
    try {
      String payload = objectMapper.writeValueAsString(body);
      HttpRequest request =
          HttpRequest.newBuilder(buildMethodUri("sendMessage"))
              .timeout(Duration.ofMillis(config.httpTimeoutMs()))
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
              .build();
      HttpResponse<String> response =
          httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        return SendResult.failure(
            "TELEGRAM_HTTP_" + response.statusCode(),
            "Telegram API trả mã lỗi HTTP " + response.statusCode());
      }
      JsonNode root = objectMapper.readTree(response.body());
      if (!root.path("ok").asBoolean(false)) {
        int errorCode = root.path("error_code").asInt(0);
        return SendResult.failure(
            "TELEGRAM_API_ERROR_" + errorCode, "Telegram từ chối gửi tin nhắn.");
      }
      return SendResult.success();
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      return SendResult.failure("TELEGRAM_INTERRUPTED", "Yêu cầu Telegram bị gián đoạn.");
    } catch (IOException | RuntimeException ex) {
      return SendResult.failure(
          "TELEGRAM_TRANSPORT_ERROR", "Lỗi kết nối Telegram (" + ex.getClass().getSimpleName() + ")");
    }
  }

  public GetUpdatesResult getUpdates(long offset, int timeoutSeconds) {
    if (!config.configured()) {
      return new GetUpdatesResult(List.of(), offset);
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("offset", offset);
    body.put("timeout", timeoutSeconds);
    body.put("allowed_updates", List.of("message"));
    int requestTimeoutMs = config.httpTimeoutMs() + Math.max(timeoutSeconds, 0) * 1000;
    try {
      String payload = objectMapper.writeValueAsString(body);
      HttpRequest request =
          HttpRequest.newBuilder(buildMethodUri("getUpdates"))
              .timeout(Duration.ofMillis(requestTimeoutMs))
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
              .build();
      HttpResponse<String> response =
          httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        throw new TelegramApiException("HTTP " + response.statusCode());
      }
      JsonNode root = objectMapper.readTree(response.body());
      if (!root.path("ok").asBoolean(false)) {
        throw new TelegramApiException("API error_code=" + root.path("error_code").asInt(0));
      }
      JsonNode results = root.get("result");
      if (results == null || !results.isArray()) {
        return new GetUpdatesResult(List.of(), offset);
      }
      long nextOffset = offset;
      List<TelegramUpdate> updates = new ArrayList<>();
      for (JsonNode item : results) {
        long updateId = item.path("update_id").asLong(-1L);
        if (updateId < 0) {
          continue;
        }
        // Advance offset across every valid update_id, including skipped group/non-text items
        // (r5122816261), so polling never stalls on an earlier ignored update.
        if (updateId >= nextOffset) {
          nextOffset = updateId + 1;
        }
        JsonNode message = item.get("message");
        if (message == null || !message.isObject()) {
          continue;
        }
        JsonNode chat = message.get("chat");
        String text = message.path("text").textValue();
        if (chat == null || !chat.has("id") || text == null) {
          continue;
        }
        long chatId = chat.get("id").asLong();
        String chatType = chat.path("type").textValue();
        if (!"private".equals(chatType)) {
          // Reject group/supergroup/channel updates at the Telegram client boundary (r5121719729).
          continue;
        }
        String username = message.path("from").path("username").textValue();
        updates.add(new TelegramUpdate(updateId, chatId, chatType, username, text.trim()));
      }
      return new GetUpdatesResult(updates, nextOffset);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new TelegramApiException("Interrupted");
    } catch (IOException ex) {
      throw new TelegramApiException(ex.getClass().getSimpleName());
    }
  }

  private URI buildMethodUri(String method) {
    return URI.create(config.apiBaseUrl() + "/bot" + config.botToken() + "/" + method);
  }

  public record SendResult(boolean ok, String errorCode, String safeErrorMessage) {
    public static SendResult success() {
      return new SendResult(true, null, null);
    }

    public static SendResult failure(String code, String safeMessage) {
      return new SendResult(false, code, safeMessage);
    }
  }

  public record GetUpdatesResult(List<TelegramUpdate> updates, long nextOffset) {}

  public record TelegramUpdate(
      long updateId, long chatId, String chatType, String username, String text) {

    public boolean isPrivateChat() {
      return "private".equals(chatType);
    }
  }

  public static class TelegramApiException extends RuntimeException {
    public TelegramApiException(String safeMessage) {
      super(safeMessage);
    }
  }
}
