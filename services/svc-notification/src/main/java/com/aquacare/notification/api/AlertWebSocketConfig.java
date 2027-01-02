package com.aquacare.notification.api;

import com.aquacare.notification.infrastructure.NotificationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** Registers {@code /ws/v1/alerts/live} with strict origin patterns (AsyncAPI 2.6, OOP-84). */
@Configuration
@EnableWebSocket
public class AlertWebSocketConfig implements WebSocketConfigurer {

  private final AlertWebSocketHandler handler;
  private final NotificationProperties properties;

  public AlertWebSocketConfig(AlertWebSocketHandler handler, NotificationProperties properties) {
    this.handler = handler;
    this.properties = properties;
  }

  @Override
  public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
    registry
        .addHandler(handler, AlertWebSocketHandler.PATH)
        .setAllowedOriginPatterns(properties.ws().allowedOriginPatterns().toArray(String[]::new));
  }
}
