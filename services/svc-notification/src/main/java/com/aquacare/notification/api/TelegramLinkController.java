package com.aquacare.notification.api;

import com.aquacare.common.security.AquaCareAuthorizationGuard;
import com.aquacare.common.security.AquaCareRole;
import com.aquacare.common.security.AuthenticatedPrincipal;
import com.aquacare.notification.application.TelegramLinkService;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** REST API for linking/unlinking a user's Telegram chat via one-time code (V-42, OOP-84). */
@RestController
@RequestMapping(path = "/api/v1/notifications/telegram", produces = MediaType.APPLICATION_JSON_VALUE)
public class TelegramLinkController {

  private final TelegramLinkService telegramLinkService;
  private final AquaCareAuthorizationGuard authorizationGuard;

  public TelegramLinkController(
      TelegramLinkService telegramLinkService, AquaCareAuthorizationGuard authorizationGuard) {
    this.telegramLinkService = telegramLinkService;
    this.authorizationGuard = authorizationGuard;
  }

  @GetMapping
  public TelegramLinkStatusResponse getStatus(@AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER, AquaCareRole.ADMIN);
    TelegramLinkService.TelegramLinkStatus status = telegramLinkService.statusFor(principal.userId());
    return new TelegramLinkStatusResponse(
        status.linked(), status.telegramUsername(), status.linkedAt());
  }

  @PostMapping("/link-code")
  @ResponseStatus(HttpStatus.CREATED)
  public TelegramLinkCodeResponse createLinkCode(@AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER, AquaCareRole.ADMIN);
    TelegramLinkService.TelegramLinkCodeResult result =
        telegramLinkService.issueLinkCode(principal.userId());
    return new TelegramLinkCodeResponse(
        result.code(),
        result.expiresAt(),
        result.expiresInSeconds(),
        result.botUsername(),
        result.deepLink());
  }

  @DeleteMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void unlink(@AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER, AquaCareRole.ADMIN);
    telegramLinkService.unlink(principal.userId());
  }

  public record TelegramLinkStatusResponse(
      boolean linked, String telegramUsername, Instant linkedAt) {}

  public record TelegramLinkCodeResponse(
      String code, Instant expiresAt, long expiresInSeconds, String botUsername, String deepLink) {}
}
