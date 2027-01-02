package com.aquacare.notification.infrastructure;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * JDBC repository for Telegram account links, one-time link tokens, and bot polling cursor state
 * (V-42).
 */
@Repository
public class TelegramLinkRepository {

  private static final String DEFAULT_BOT_KEY = "default";

  private final JdbcTemplate jdbc;

  public TelegramLinkRepository(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public void invalidateUnusedTokens(UUID userId, Instant now) {
    jdbc.update(
        "UPDATE notification_schema.telegram_link_tokens SET used_at = ? "
            + "WHERE user_id = ? AND used_at IS NULL",
        toUtc(now),
        userId);
  }

  public void insertToken(String tokenHash, UUID userId, Instant expiresAt, Instant createdAt) {
    jdbc.update(
        "INSERT INTO notification_schema.telegram_link_tokens "
            + "(token_hash, user_id, expires_at, used_at, created_at) "
            + "VALUES (?, ?, ?, NULL, ?)",
        tokenHash,
        userId,
        toUtc(expiresAt),
        toUtc(createdAt));
  }

  /** Atomically consumes a valid unused token once, returning its owner user UUID if valid. */
  public Optional<UUID> consumeToken(String tokenHash, Instant now) {
    List<UUID> owners =
        jdbc.query(
            "UPDATE notification_schema.telegram_link_tokens "
                + "SET used_at = ? "
                + "WHERE token_hash = ? AND used_at IS NULL AND expires_at > ? "
                + "RETURNING user_id",
            (rs, rowNum) -> rs.getObject("user_id", UUID.class),
            toUtc(now),
            tokenHash,
            toUtc(now));
    return owners.stream().findFirst();
  }

  public void upsertLink(UUID userId, long chatId, String username, Instant now) {
    // Release the chat_id from any previously linked AquaCare account before binding it here.
    jdbc.update(
        "DELETE FROM notification_schema.telegram_links WHERE chat_id = ? AND user_id <> ?",
        chatId,
        userId);
    jdbc.update(
        "INSERT INTO notification_schema.telegram_links "
            + "(user_id, chat_id, telegram_username, linked_at, updated_at) "
            + "VALUES (?, ?, ?, ?, ?) "
            + "ON CONFLICT (user_id) DO UPDATE SET "
            + "chat_id = EXCLUDED.chat_id, "
            + "telegram_username = EXCLUDED.telegram_username, "
            + "linked_at = EXCLUDED.linked_at, "
            + "updated_at = EXCLUDED.updated_at",
        userId,
        chatId,
        username,
        toUtc(now),
        toUtc(now));
  }

  public Optional<TelegramLinkRow> findByUserId(UUID userId) {
    return jdbc.query(
            "SELECT user_id, chat_id, telegram_username, linked_at "
                + "FROM notification_schema.telegram_links WHERE user_id = ?",
            (rs, rowNum) ->
                new TelegramLinkRow(
                    rs.getObject("user_id", UUID.class),
                    rs.getLong("chat_id"),
                    rs.getString("telegram_username"),
                    toInstant(rs.getObject("linked_at", OffsetDateTime.class))),
            userId)
        .stream()
        .findFirst();
  }

  public void deleteByUserId(UUID userId) {
    jdbc.update("DELETE FROM notification_schema.telegram_links WHERE user_id = ?", userId);
  }

  public Optional<Long> acquirePollLease(Instant now, Instant leaseUntil) {
    List<Long> offsets =
        jdbc.query(
            "UPDATE notification_schema.telegram_bot_state "
                + "SET poll_locked_until = ?, updated_at = ? "
                + "WHERE bot_key = ? AND (poll_locked_until IS NULL OR poll_locked_until <= ?) "
                + "RETURNING last_update_id",
            (rs, rowNum) -> rs.getLong("last_update_id"),
            toUtc(leaseUntil),
            toUtc(now),
            DEFAULT_BOT_KEY,
            toUtc(now));
    return offsets.stream().findFirst();
  }

  public void completePollLease(long lastUpdateId, Instant now) {
    jdbc.update(
        "UPDATE notification_schema.telegram_bot_state "
            + "SET last_update_id = GREATEST(last_update_id, ?), poll_locked_until = NULL, "
            + "updated_at = ? "
            + "WHERE bot_key = ?",
        lastUpdateId,
        toUtc(now),
        DEFAULT_BOT_KEY);
  }

  public void releasePollLease(Instant now) {
    jdbc.update(
        "UPDATE notification_schema.telegram_bot_state "
            + "SET poll_locked_until = NULL, updated_at = ? "
            + "WHERE bot_key = ?",
        toUtc(now),
        DEFAULT_BOT_KEY);
  }

  private static OffsetDateTime toUtc(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
  }

  private static Instant toInstant(OffsetDateTime ts) {
    return ts == null ? null : ts.toInstant();
  }

  public record TelegramLinkRow(
      UUID userId, long chatId, String telegramUsername, Instant linkedAt) {}
}
