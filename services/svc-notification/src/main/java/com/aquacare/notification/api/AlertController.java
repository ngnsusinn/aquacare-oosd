package com.aquacare.notification.api;

import com.aquacare.common.security.AquaCareAuthorizationGuard;
import com.aquacare.common.security.AquaCareRole;
import com.aquacare.common.security.AuthenticatedPrincipal;
import com.aquacare.notification.application.AlertQueryService;
import com.aquacare.notification.application.NotificationApiException;
import com.aquacare.notification.domain.AlertRecord;
import com.aquacare.notification.domain.AlertSeverity;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST API for alert history and read state (contracts/openapi.yaml v0.2.6, OOP-84). */
@RestController
@RequestMapping(path = "/api/v1/alerts", produces = MediaType.APPLICATION_JSON_VALUE)
public class AlertController {

  private final AlertQueryService queryService;
  private final AquaCareAuthorizationGuard authorizationGuard;

  public AlertController(
      AlertQueryService queryService, AquaCareAuthorizationGuard authorizationGuard) {
    this.queryService = queryService;
    this.authorizationGuard = authorizationGuard;
  }

  @GetMapping
  public List<AlertResponse> listAlerts(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam(name = "pondId", required = false) String rawPondId,
      @RequestParam(name = "from", required = false) String rawFrom,
      @RequestParam(name = "to", required = false) String rawTo,
      @RequestParam(name = "severity", required = false) String rawSeverity,
      @RequestParam(name = "isRead", required = false) String rawIsRead) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER, AquaCareRole.ADMIN);
    UUID pondId = parseOptionalUuid(rawPondId, "pondId");
    Instant from = parseOptionalInstant(rawFrom, "from");
    Instant to = parseOptionalInstant(rawTo, "to");
    AlertSeverity severity = parseOptionalSeverity(rawSeverity);
    Boolean isRead = parseOptionalBoolean(rawIsRead, "isRead");
    return queryService.listAlerts(principal.userId(), pondId, from, to, severity, isRead).stream()
        .map(AlertResponse::from)
        .toList();
  }

  @PatchMapping("/{alertId}/read")
  public AlertResponse markRead(
      @AuthenticationPrincipal Jwt jwt, @PathVariable("alertId") String rawAlertId) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER, AquaCareRole.ADMIN);
    UUID alertId = parseRequiredUuid(rawAlertId, "alertId");
    return AlertResponse.from(queryService.markRead(alertId, principal.userId()));
  }

  @PostMapping("/read-all")
  public ReadAllResponse markAllRead(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam(name = "pondId", required = false) String rawPondId) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER, AquaCareRole.ADMIN);
    UUID pondId = parseOptionalUuid(rawPondId, "pondId");
    return new ReadAllResponse(queryService.markAllRead(principal.userId(), pondId));
  }

  private static UUID parseOptionalUuid(String raw, String field) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    return parseRequiredUuid(raw, field);
  }

  private static UUID parseRequiredUuid(String raw, String field) {
    try {
      UUID parsed = UUID.fromString(raw.trim());
      if (!parsed.toString().equalsIgnoreCase(raw.trim())) {
        throw invalidParam(field + " phải là UUID hợp lệ.");
      }
      return parsed;
    } catch (IllegalArgumentException ex) {
      throw invalidParam(field + " phải là UUID hợp lệ.");
    }
  }

  private static Instant parseOptionalInstant(String raw, String field) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return OffsetDateTime.parse(raw.trim()).toInstant();
    } catch (DateTimeParseException ex) {
      throw invalidParam(field + " phải đúng định dạng thời gian ISO-8601 có múi giờ.");
    }
  }

  private static AlertSeverity parseOptionalSeverity(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return AlertSeverity.valueOf(raw.trim());
    } catch (IllegalArgumentException ex) {
      throw invalidParam("severity chỉ hỗ trợ INFO, WARNING, CRITICAL.");
    }
  }

  private static Boolean parseOptionalBoolean(String raw, String field) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    if ("true".equalsIgnoreCase(raw.trim())) {
      return Boolean.TRUE;
    }
    if ("false".equalsIgnoreCase(raw.trim())) {
      return Boolean.FALSE;
    }
    throw invalidParam(field + " chỉ nhận true hoặc false.");
  }

  private static NotificationApiException invalidParam(String message) {
    return new NotificationApiException(422, "VALIDATION_ERROR", message);
  }

  public record AlertResponse(
      UUID id,
      UUID pondId,
      String pondName,
      String source,
      String eventType,
      String channel,
      String severity,
      String message,
      Instant triggeredAt,
      boolean isRead,
      Instant readAt) {

    public static AlertResponse from(AlertRecord alert) {
      return new AlertResponse(
          alert.id(),
          alert.pondId(),
          alert.pondName(),
          alert.source().name(),
          alert.eventType().name(),
          alert.channel() == null ? null : alert.channel().name(),
          alert.severity().name(),
          alert.message(),
          alert.triggeredAt(),
          alert.isRead(),
          alert.readAt());
    }
  }

  public record ReadAllResponse(int updatedCount) {}
}
