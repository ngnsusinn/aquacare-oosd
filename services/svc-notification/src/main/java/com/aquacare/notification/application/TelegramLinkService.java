package com.aquacare.notification.application;

import com.aquacare.notification.infrastructure.NotificationProperties;
import com.aquacare.notification.infrastructure.TelegramLinkRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages one-time expiring Telegram link codes and account chat bindings (V-42). Raw link codes
 * are never stored in PostgreSQL; only SHA-256 hex digests are persisted.
 */
@Service
public class TelegramLinkService {

  private static final int CODE_BYTES = 18;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final TelegramLinkRepository repository;
  private final NotificationProperties properties;
  private final Clock clock;

  public TelegramLinkService(
      TelegramLinkRepository repository, NotificationProperties properties, Clock clock) {
    this.repository = repository;
    this.properties = properties;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public TelegramLinkStatus statusFor(UUID userId) {
    Optional<TelegramLinkRepository.TelegramLinkRow> row = repository.findByUserId(userId);
    if (row.isEmpty()) {
      return new TelegramLinkStatus(false, null, null);
    }
    TelegramLinkRepository.TelegramLinkRow link = row.get();
    return new TelegramLinkStatus(true, link.telegramUsername(), link.linkedAt());
  }

  @Transactional
  public TelegramLinkCodeResult issueLinkCode(UUID userId) {
    Instant now = clock.instant();
    long ttlSeconds = properties.telegram().linkTtlSeconds();
    Instant expiresAt = now.plusSeconds(ttlSeconds);

    byte[] rawBytes = new byte[CODE_BYTES];
    RANDOM.nextBytes(rawBytes);
    String code = Base64.getUrlEncoder().withoutPadding().encodeToString(rawBytes);
    String tokenHash = sha256Hex(code);

    repository.invalidateUnusedTokens(userId, now);
    repository.insertToken(tokenHash, userId, expiresAt, now);

    String botUsername = properties.telegram().botUsername();
    String normalizedBot = botUsername == null || botUsername.isBlank() ? null : botUsername;
    String deepLink =
        normalizedBot == null ? null : "https://t.me/" + normalizedBot + "?start=" + code;
    return new TelegramLinkCodeResult(code, expiresAt, ttlSeconds, normalizedBot, deepLink);
  }

  @Transactional
  public boolean completeLinking(
      String rawCode, long chatId, String chatType, String telegramUsername) {
    if (!"private".equals(chatType) || rawCode == null || rawCode.isBlank()) {
      return false;
    }
    Instant now = clock.instant();
    Optional<UUID> owner = repository.consumeToken(sha256Hex(rawCode.trim()), now);
    if (owner.isEmpty()) {
      return false;
    }
    String safeUsername =
        telegramUsername == null || telegramUsername.isBlank()
            ? null
            : telegramUsername.trim().substring(0, Math.min(telegramUsername.trim().length(), 64));
    repository.upsertLink(owner.get(), chatId, safeUsername, now);
    return true;
  }

  @Transactional
  public void unlink(UUID userId) {
    repository.deleteByUserId(userId);
  }

  private static String sha256Hex(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hashed = digest.digest(value.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hashed);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 unavailable", ex);
    }
  }

  public record TelegramLinkStatus(boolean linked, String telegramUsername, Instant linkedAt) {}

  public record TelegramLinkCodeResult(
      String code, Instant expiresAt, long expiresInSeconds, String botUsername, String deepLink) {}
}
