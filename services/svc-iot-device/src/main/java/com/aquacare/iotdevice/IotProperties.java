package com.aquacare.iotdevice;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.Assert;

/**
 * Cấu hình của svc-iot-device (tiền tố {@code aquacare}).
 *
 * <p>Ánh xạ MAC sang ao được quản lý động qua bảng {@code iot_device_schema.device_runtime_states}
 * cập nhật từ sự kiện RabbitMQ {@code pond.mac.bound} và {@code pond.mac.unbound} (OOP-29).
 */
@ConfigurationProperties("aquacare")
public record IotProperties(
    Mqtt mqtt, Ws ws, Heartbeat heartbeat, Threshold threshold, Command command, Ota ota) {

  @ConstructorBinding
  public IotProperties {
    if (ws == null) {
      ws = new Ws(List.of());
    }
    if (heartbeat == null) {
      heartbeat =
          new Heartbeat(
              Heartbeat.DEFAULT_OFFLINE_TIMEOUT_SECONDS,
              Heartbeat.DEFAULT_CHECK_INTERVAL_MS,
              Heartbeat.DEFAULT_REBOOT_TOLERANCE_SECONDS,
              true);
    }
    if (threshold == null) {
      threshold = new Threshold(Threshold.DEFAULT_MAX_FUTURE_SKEW_SECONDS);
    }
    if (command == null) {
      command =
          new Command(
              Command.DEFAULT_ACK_TIMEOUT_MS,
              Command.DEFAULT_TIMEOUT_CHECK_INTERVAL_MS,
              Command.DEFAULT_MQTT_PUBLISH_TIMEOUT_MS,
              true);
    }
    if (ota == null) {
      ota = Ota.defaults();
    }
  }

  public IotProperties(Mqtt mqtt, Ws ws, Heartbeat heartbeat) {
    this(mqtt, ws, heartbeat, null, null, null);
  }

  public IotProperties(Mqtt mqtt, Ws ws, Heartbeat heartbeat, Threshold threshold) {
    this(mqtt, ws, heartbeat, threshold, null, null);
  }

  public IotProperties(
      Mqtt mqtt, Ws ws, Heartbeat heartbeat, Threshold threshold, Command command) {
    this(mqtt, ws, heartbeat, threshold, command, null);
  }

  public record Mqtt(String url, String username, String password, String clientId) {
    public Mqtt {
      Assert.hasText(url, "MQTT_URL must not be blank");
      Assert.hasText(username, "MQTT_USERNAME must not be blank");
      Assert.hasText(password, "MQTT_PASSWORD must not be blank");
      Assert.hasText(clientId, "MQTT_CLIENT_ID must not be blank");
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
      Assert.isTrue(
          keepaliveIntervalMs > 0L,
          "aquacare.ws.keepalive-interval-ms must be > 0");
      Assert.isTrue(
          keepaliveCheckIntervalMs > 0L,
          "aquacare.ws.keepalive-check-interval-ms must be > 0");
      Assert.isTrue(
          keepaliveCheckIntervalMs < MAX_KEEPALIVE_WINDOW_MS
              && keepaliveIntervalMs <= MAX_KEEPALIVE_WINDOW_MS - keepaliveCheckIntervalMs,
          "aquacare.ws.keepalive-interval-ms + aquacare.ws.keepalive-check-interval-ms must be <= "
              + MAX_KEEPALIVE_WINDOW_MS
              + " to keep headroom below Kong read_timeout ("
              + KONG_READ_TIMEOUT_MS
              + " ms)");
    }

    public Ws(List<String> allowedOriginPatterns) {
      this(
          allowedOriginPatterns,
          DEFAULT_KEEPALIVE_INTERVAL_MS,
          DEFAULT_KEEPALIVE_CHECK_INTERVAL_MS);
    }

    public Ws(List<String> allowedOriginPatterns, long keepaliveIntervalMs) {
      this(allowedOriginPatterns, keepaliveIntervalMs, DEFAULT_KEEPALIVE_CHECK_INTERVAL_MS);
    }

    public Duration keepaliveInterval() {
      return Duration.ofMillis(keepaliveIntervalMs);
    }

    public Duration keepaliveCheckInterval() {
      return Duration.ofMillis(keepaliveCheckIntervalMs);
    }
  }

  public record Heartbeat(
      long offlineTimeoutSeconds,
      long offlineCheckIntervalMs,
      long rebootToleranceSeconds,
      boolean detectorEnabled) {

    public static final long DEFAULT_OFFLINE_TIMEOUT_SECONDS = 90L;
    public static final long DEFAULT_CHECK_INTERVAL_MS = 5000L;
    public static final long DEFAULT_REBOOT_TOLERANCE_SECONDS = 5L;

    public Heartbeat {
      Assert.isTrue(
          offlineTimeoutSeconds > 0L,
          "aquacare.heartbeat.offline-timeout-seconds must be > 0");
      Assert.isTrue(
          offlineCheckIntervalMs > 0L,
          "aquacare.heartbeat.offline-check-interval-ms must be > 0");
      Assert.isTrue(
          rebootToleranceSeconds >= 0L,
          "aquacare.heartbeat.reboot-tolerance-seconds must be >= 0");
    }

    public Duration offlineTimeout() {
      return Duration.ofSeconds(offlineTimeoutSeconds);
    }

    public Duration rebootTolerance() {
      return Duration.ofSeconds(rebootToleranceSeconds);
    }
  }

  public record Threshold(@DefaultValue("300") long maxFutureSkewSeconds) {

    public static final long DEFAULT_MAX_FUTURE_SKEW_SECONDS = 300L;

    @ConstructorBinding
    public Threshold {
      Assert.isTrue(
          maxFutureSkewSeconds >= 0L,
          "aquacare.threshold.max-future-skew-seconds must be >= 0");
    }

    public Duration maxFutureSkew() {
      return Duration.ofSeconds(maxFutureSkewSeconds);
    }
  }

  public record Command(
      @DefaultValue("3000") long ackTimeoutMs,
      @DefaultValue("250") long timeoutCheckIntervalMs,
      @DefaultValue("2000") long mqttPublishTimeoutMs,
      @DefaultValue("true") boolean timeoutDetectorEnabled) {

    public static final long DEFAULT_ACK_TIMEOUT_MS = 3_000L;
    public static final long DEFAULT_TIMEOUT_CHECK_INTERVAL_MS = 250L;
    public static final long DEFAULT_MQTT_PUBLISH_TIMEOUT_MS = 2_000L;

    @ConstructorBinding
    public Command {
      Assert.isTrue(ackTimeoutMs > 0L, "aquacare.command.ack-timeout-ms must be > 0");
      Assert.isTrue(
          timeoutCheckIntervalMs > 0L, "aquacare.command.timeout-check-interval-ms must be > 0");
      Assert.isTrue(
          mqttPublishTimeoutMs > 0L, "aquacare.command.mqtt-publish-timeout-ms must be > 0");
    }

    public Duration ackTimeout() {
      return Duration.ofMillis(ackTimeoutMs);
    }
  }

  public record Ota(
      @DefaultValue("") String signingPublicKey,
      @DefaultValue("") String signingPublicKeyLocation,
      @DefaultValue("/data/firmware") String storageDir,
      @DefaultValue("10485760") long maxUploadBytes,
      @DefaultValue("") String downloadTokenSecret,
      @DefaultValue("900") long downloadTokenTtlSeconds,
      @DefaultValue("https://localhost:8443") String downloadPublicBaseUrl,
      @DefaultValue("false") boolean allowInsecureDownloadUrl,
      @DefaultValue("600") long jobTimeoutSeconds,
      @DefaultValue("5000") long timeoutCheckIntervalMs,
      @DefaultValue("true") boolean timeoutDetectorEnabled,
      @DefaultValue("") String mockFeedingActiveMacs) {

    public static final String DEFAULT_STORAGE_DIR = "/data/firmware";
    public static final long DEFAULT_MAX_UPLOAD_BYTES = 10L * 1024L * 1024L;
    public static final long DEFAULT_DOWNLOAD_TOKEN_TTL_SECONDS = 900L;
    public static final String DEFAULT_DOWNLOAD_PUBLIC_BASE_URL = "https://localhost:8443";
    public static final long DEFAULT_JOB_TIMEOUT_SECONDS = 600L;
    public static final long DEFAULT_TIMEOUT_CHECK_INTERVAL_MS = 5_000L;
    public static final long MIN_SIGNATURE_TRAILER_BYTES = 512L;

    @ConstructorBinding
    public Ota {
      signingPublicKey = signingPublicKey == null ? "" : signingPublicKey.trim();
      signingPublicKeyLocation =
          signingPublicKeyLocation == null ? "" : signingPublicKeyLocation.trim();
      storageDir = storageDir == null || storageDir.isBlank()
          ? DEFAULT_STORAGE_DIR : storageDir.trim();
      downloadTokenSecret = downloadTokenSecret == null ? "" : downloadTokenSecret.trim();
      downloadPublicBaseUrl =
          downloadPublicBaseUrl == null || downloadPublicBaseUrl.isBlank()
              ? DEFAULT_DOWNLOAD_PUBLIC_BASE_URL
              : stripTrailingSlash(downloadPublicBaseUrl.trim());
      mockFeedingActiveMacs = mockFeedingActiveMacs == null ? "" : mockFeedingActiveMacs.trim();

      Assert.isTrue(
          maxUploadBytes > MIN_SIGNATURE_TRAILER_BYTES,
          "aquacare.ota.max-upload-bytes must be > 512");
      Assert.isTrue(
          downloadTokenTtlSeconds > 0L,
          "aquacare.ota.download-token-ttl-seconds must be > 0");
      Assert.isTrue(
          jobTimeoutSeconds > 0L,
          "aquacare.ota.job-timeout-seconds must be > 0");
      Assert.isTrue(
          timeoutCheckIntervalMs > 0L,
          "aquacare.ota.timeout-check-interval-ms must be > 0");
      boolean httpsUrl = downloadPublicBaseUrl.startsWith("https://");
      boolean httpUrl = downloadPublicBaseUrl.startsWith("http://");
      Assert.isTrue(
          httpsUrl || (allowInsecureDownloadUrl && httpUrl),
          "OTA_DOWNLOAD_PUBLIC_BASE_URL must use https:// (set"
              + " OTA_ALLOW_INSECURE_DOWNLOAD_URL=true only for local testing)");
    }

    public static Ota defaults() {
      return new Ota(
          "",
          "",
          DEFAULT_STORAGE_DIR,
          DEFAULT_MAX_UPLOAD_BYTES,
          "",
          DEFAULT_DOWNLOAD_TOKEN_TTL_SECONDS,
          DEFAULT_DOWNLOAD_PUBLIC_BASE_URL,
          false,
          DEFAULT_JOB_TIMEOUT_SECONDS,
          DEFAULT_TIMEOUT_CHECK_INTERVAL_MS,
          true,
          "");
    }

    public Duration downloadTokenTtl() {
      return Duration.ofSeconds(downloadTokenTtlSeconds);
    }

    public Duration jobTimeout() {
      return Duration.ofSeconds(jobTimeoutSeconds);
    }

    private static String stripTrailingSlash(String url) {
      return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
  }
}
