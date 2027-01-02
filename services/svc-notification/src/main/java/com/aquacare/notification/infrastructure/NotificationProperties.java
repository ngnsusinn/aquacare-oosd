package com.aquacare.notification.infrastructure;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.Assert;

/** Strongly typed configuration properties for {@code svc-notification} (fail-fast). */
@ConfigurationProperties("aquacare")
public record NotificationProperties(
    Ws ws,
    Dedup dedup,
    Delivery delivery,
    DlqOutbox dlqOutbox,
    PendingReplay pendingReplay,
    Smtp smtp,
    Telegram telegram) {

  @ConstructorBinding
  public NotificationProperties {
    if (ws == null) {
      ws =
          new Ws(
              List.of(), Ws.DEFAULT_KEEPALIVE_INTERVAL_MS, Ws.DEFAULT_KEEPALIVE_CHECK_INTERVAL_MS);
    }
    if (dedup == null) {
      dedup =
          new Dedup(
              Dedup.DEFAULT_COOLDOWN_MINUTES, 0L, Dedup.DEFAULT_REMINDER_CHECK_DELAY_MS, true);
    }
    if (delivery == null) {
      delivery =
          new Delivery(
              Delivery.DEFAULT_MAX_RETRIES,
              Delivery.DEFAULT_BASE_RETRY_DELAY_SECONDS,
              Delivery.DEFAULT_POLL_DELAY_MS,
              Delivery.DEFAULT_BATCH_SIZE,
              true,
              Delivery.DEFAULT_WS_WORKERS,
              Delivery.DEFAULT_EMAIL_WORKERS,
              Delivery.DEFAULT_MESSAGING_WORKERS,
              Delivery.DEFAULT_LEASE_SECONDS);
    }
    if (dlqOutbox == null) {
      dlqOutbox =
          new DlqOutbox(
              DlqOutbox.DEFAULT_POLL_DELAY_MS,
              DlqOutbox.DEFAULT_BATCH_SIZE,
              DlqOutbox.DEFAULT_BASE_RETRY_DELAY_SECONDS,
              DlqOutbox.DEFAULT_MAX_RETRY_DELAY_SECONDS,
              DlqOutbox.DEFAULT_PUBLISH_CONFIRM_TIMEOUT_MS,
              true);
    }
    if (pendingReplay == null) {
      pendingReplay =
          new PendingReplay(
              PendingReplay.DEFAULT_POLL_DELAY_MS, PendingReplay.DEFAULT_BATCH_SIZE, true);
    }
    if (smtp == null) {
      smtp =
          new Smtp(
              "",
              587,
              "",
              "",
              "no-reply@aquacare.local",
              true,
              true,
              false,
              2500,
              3000,
              3000);
    }
    if (telegram == null) {
      telegram =
          new Telegram(
              "",
              "",
              Telegram.DEFAULT_API_BASE_URL,
              true,
              2000L,
              15,
              3000,
              600L,
              30L);
    }
  }

  public record Ws(
      List<String> allowedOriginPatterns,
      @DefaultValue("25000") long keepaliveIntervalMs,
      @DefaultValue("5000") long keepaliveCheckIntervalMs) {

    public static final long DEFAULT_KEEPALIVE_INTERVAL_MS = 25_000L;
    public static final long DEFAULT_KEEPALIVE_CHECK_INTERVAL_MS = 5_000L;
    public static final long KONG_READ_TIMEOUT_MS = 60_000L;
    public static final long KEEPALIVE_SAFETY_MARGIN_MS = 5_000L;
    public static final long MAX_KEEPALIVE_WINDOW_MS =
        KONG_READ_TIMEOUT_MS - KEEPALIVE_SAFETY_MARGIN_MS;

    @ConstructorBinding
    public Ws {
      allowedOriginPatterns =
          allowedOriginPatterns == null ? List.of() : List.copyOf(allowedOriginPatterns);
      Assert.isTrue(keepaliveIntervalMs > 0L, "aquacare.ws.keepalive-interval-ms must be > 0");
      Assert.isTrue(
          keepaliveCheckIntervalMs > 0L, "aquacare.ws.keepalive-check-interval-ms must be > 0");
      Assert.isTrue(
          keepaliveCheckIntervalMs < MAX_KEEPALIVE_WINDOW_MS
              && keepaliveIntervalMs <= MAX_KEEPALIVE_WINDOW_MS - keepaliveCheckIntervalMs,
          "aquacare.ws.keepalive-interval-ms + aquacare.ws.keepalive-check-interval-ms must be <= "
              + MAX_KEEPALIVE_WINDOW_MS);
    }
  }

  public record Dedup(
      @DefaultValue("30") long cooldownMinutes,
      @DefaultValue("0") long reminderIntervalSeconds,
      @DefaultValue("1000") long reminderCheckDelayMs,
      @DefaultValue("true") boolean reminderEnabled) {

    public static final long DEFAULT_COOLDOWN_MINUTES = 30L;
    public static final long DEFAULT_REMINDER_CHECK_DELAY_MS = 1_000L;

    @ConstructorBinding
    public Dedup {
      Assert.isTrue(cooldownMinutes >= 0L, "aquacare.dedup.cooldown-minutes must be >= 0");
      Assert.isTrue(
          reminderIntervalSeconds >= 0L, "aquacare.dedup.reminder-interval-seconds must be >= 0");
      Assert.isTrue(
          reminderCheckDelayMs > 0L, "aquacare.dedup.reminder-check-delay-ms must be > 0");
    }

    public Duration cooldownDuration() {
      return Duration.ofMinutes(cooldownMinutes);
    }

    public Duration reminderInterval() {
      if (reminderIntervalSeconds > 0L) {
        return Duration.ofSeconds(reminderIntervalSeconds);
      }
      return Duration.ofMinutes(cooldownMinutes);
    }
  }

  public record Delivery(
      @DefaultValue("3") int maxRetries,
      @DefaultValue("1") long baseRetryDelaySeconds,
      @DefaultValue("500") long pollDelayMs,
      @DefaultValue("50") int batchSize,
      @DefaultValue("true") boolean dispatcherEnabled,
      @DefaultValue("2") int wsWorkers,
      @DefaultValue("4") int emailWorkers,
      @DefaultValue("4") int messagingWorkers,
      @DefaultValue("30") long leaseSeconds) {

    public static final int DEFAULT_MAX_RETRIES = 3;
    public static final long DEFAULT_BASE_RETRY_DELAY_SECONDS = 1L;
    public static final long DEFAULT_POLL_DELAY_MS = 500L;
    public static final int DEFAULT_BATCH_SIZE = 50;
    public static final int DEFAULT_WS_WORKERS = 2;
    public static final int DEFAULT_EMAIL_WORKERS = 4;
    public static final int DEFAULT_MESSAGING_WORKERS = 4;
    public static final long DEFAULT_LEASE_SECONDS = 30L;

    @ConstructorBinding
    public Delivery {
      Assert.isTrue(maxRetries >= 1, "aquacare.delivery.max-retries must be >= 1");
      Assert.isTrue(
          baseRetryDelaySeconds >= 0L, "aquacare.delivery.base-retry-delay-seconds must be >= 0");
      Assert.isTrue(pollDelayMs > 0L, "aquacare.delivery.poll-delay-ms must be > 0");
      Assert.isTrue(batchSize > 0, "aquacare.delivery.batch-size must be > 0");
      Assert.isTrue(wsWorkers > 0, "aquacare.delivery.ws-workers must be > 0");
      Assert.isTrue(emailWorkers > 0, "aquacare.delivery.email-workers must be > 0");
      Assert.isTrue(messagingWorkers > 0, "aquacare.delivery.messaging-workers must be > 0");
      Assert.isTrue(leaseSeconds >= 5L, "aquacare.delivery.lease-seconds must be >= 5");
    }
  }

  public record DlqOutbox(
      @DefaultValue("1000") long pollDelayMs,
      @DefaultValue("50") int batchSize,
      @DefaultValue("1") long baseRetryDelaySeconds,
      @DefaultValue("30") long maxRetryDelaySeconds,
      @DefaultValue("5000") long publishConfirmTimeoutMs,
      @DefaultValue("true") boolean relayEnabled) {

    public static final long DEFAULT_POLL_DELAY_MS = 1_000L;
    public static final int DEFAULT_BATCH_SIZE = 50;
    public static final long DEFAULT_BASE_RETRY_DELAY_SECONDS = 1L;
    public static final long DEFAULT_MAX_RETRY_DELAY_SECONDS = 30L;
    public static final long DEFAULT_PUBLISH_CONFIRM_TIMEOUT_MS = 5_000L;

    @ConstructorBinding
    public DlqOutbox {
      Assert.isTrue(pollDelayMs > 0L, "aquacare.dlq-outbox.poll-delay-ms must be > 0");
      Assert.isTrue(batchSize > 0, "aquacare.dlq-outbox.batch-size must be > 0");
      Assert.isTrue(
          baseRetryDelaySeconds > 0L, "aquacare.dlq-outbox.base-retry-delay-seconds must be > 0");
      Assert.isTrue(
          maxRetryDelaySeconds >= baseRetryDelaySeconds,
          "aquacare.dlq-outbox.max-retry-delay-seconds must be >= base-retry-delay-seconds");
      Assert.isTrue(
          publishConfirmTimeoutMs > 0L,
          "aquacare.dlq-outbox.publish-confirm-timeout-ms must be > 0");
    }
  }

  public record PendingReplay(
      @DefaultValue("1000") long pollDelayMs,
      @DefaultValue("50") int batchSize,
      @DefaultValue("true") boolean enabled) {

    public static final long DEFAULT_POLL_DELAY_MS = 1_000L;
    public static final int DEFAULT_BATCH_SIZE = 50;

    @ConstructorBinding
    public PendingReplay {
      Assert.isTrue(pollDelayMs > 0L, "aquacare.pending-replay.poll-delay-ms must be > 0");
      Assert.isTrue(batchSize > 0, "aquacare.pending-replay.batch-size must be > 0");
    }
  }

  public record Smtp(
      @DefaultValue("") String host,
      @DefaultValue("587") int port,
      @DefaultValue("") String username,
      @DefaultValue("") String password,
      @DefaultValue("no-reply@aquacare.local") String from,
      @DefaultValue("true") boolean auth,
      @DefaultValue("true") boolean starttls,
      @DefaultValue("false") boolean ssl,
      @DefaultValue("2500") int connectionTimeoutMs,
      @DefaultValue("3000") int readTimeoutMs,
      @DefaultValue("3000") int writeTimeoutMs) {

    @ConstructorBinding
    public Smtp {
      host = host == null ? "" : host.trim();
      username = username == null ? "" : username.trim();
      password = password == null ? "" : password;
      from = from == null || from.isBlank() ? "no-reply@aquacare.local" : from.trim();
      Assert.isTrue(port > 0 && port <= 65535, "aquacare.smtp.port must be in 1..65535");
      Assert.isTrue(connectionTimeoutMs > 0, "aquacare.smtp.connection-timeout-ms must be > 0");
      Assert.isTrue(readTimeoutMs > 0, "aquacare.smtp.read-timeout-ms must be > 0");
      Assert.isTrue(writeTimeoutMs > 0, "aquacare.smtp.write-timeout-ms must be > 0");
    }

    public boolean configured() {
      return !host.isEmpty();
    }
  }

  public record Telegram(
      @DefaultValue("") String botToken,
      @DefaultValue("") String botUsername,
      @DefaultValue("https://api.telegram.org") String apiBaseUrl,
      @DefaultValue("true") boolean pollingEnabled,
      @DefaultValue("2000") long pollIntervalMs,
      @DefaultValue("15") int pollTimeoutSeconds,
      @DefaultValue("3000") int httpTimeoutMs,
      @DefaultValue("600") long linkTtlSeconds,
      @DefaultValue("30") long leaseSeconds) {

    public static final String DEFAULT_API_BASE_URL = "https://api.telegram.org";

    @ConstructorBinding
    public Telegram {
      botToken = botToken == null ? "" : botToken.trim();
      botUsername = botUsername == null ? "" : botUsername.trim().replaceFirst("^@", "");
      apiBaseUrl =
          apiBaseUrl == null || apiBaseUrl.isBlank()
              ? DEFAULT_API_BASE_URL
              : apiBaseUrl.trim().replaceAll("/+$", "");
      Assert.isTrue(pollIntervalMs > 0L, "aquacare.telegram.poll-interval-ms must be > 0");
      Assert.isTrue(
          pollTimeoutSeconds >= 0 && pollTimeoutSeconds <= 50,
          "aquacare.telegram.poll-timeout-seconds must be in 0..50");
      Assert.isTrue(httpTimeoutMs > 0, "aquacare.telegram.http-timeout-ms must be > 0");
      Assert.isTrue(linkTtlSeconds >= 30L, "aquacare.telegram.link-ttl-seconds must be >= 30");
      Assert.isTrue(
          leaseSeconds >= 5L && leaseSeconds > pollTimeoutSeconds,
          "aquacare.telegram.lease-seconds must be >= 5 and > poll-timeout-seconds");
    }

    public boolean configured() {
      return !botToken.isEmpty();
    }

    @Override
    public String toString() {
      // Never expose botToken in diagnostic logs or bean dumps (V-42).
      return "Telegram[botUsername="
          + botUsername
          + ", apiBaseUrl="
          + apiBaseUrl
          + ", pollingEnabled="
          + pollingEnabled
          + ", configured="
          + configured()
          + "]";
    }
  }
}
