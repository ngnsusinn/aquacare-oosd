package com.aquacare.notification.infrastructure;

import com.aquacare.common.security.AquaCareSecurityCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RBAC route rules for {@code svc-notification} (contracts/openapi.yaml v0.2.6, SRS FR-AUTH-001).
 * The WebSocket endpoint authenticates via the first JSON message inside {@code
 * AlertWebSocketHandler}.
 */
@Configuration
public class NotificationSecurityRulesConfig {

  @Bean
  AquaCareSecurityCustomizer notificationSecurityCustomizer() {
    return auth -> {
      auth.requestMatchers("/ws/v1/alerts/live").permitAll();
      auth.requestMatchers(
              "/api/v1/alerts",
              "/api/v1/alerts/**",
              "/api/v1/notifications",
              "/api/v1/notifications/**")
          .hasAnyRole("CUSTOMER", "ADMIN");
    };
  }
}
