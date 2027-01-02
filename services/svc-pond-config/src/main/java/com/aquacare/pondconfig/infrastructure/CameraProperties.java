package com.aquacare.pondconfig.infrastructure;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuration properties for camera session token signing and MediaMTX webhook authorization
 * (OOP-82, SRS FR-FEED-005).
 */
@ConfigurationProperties(prefix = "aquacare.camera")
public final class CameraProperties {

  public static final String DEFAULT_PUBLIC_BASE_URL = "https://localhost:8443/media";
  public static final long DEFAULT_TOKEN_TTL_SECONDS = 300L;
  public static final long MIN_TOKEN_TTL_SECONDS = 30L;
  public static final long MAX_TOKEN_TTL_SECONDS = 3600L;
  public static final int MIN_TOKEN_SECRET_BYTES = 32;
  public static final int MIN_PUBLISH_SECRET_BYTES = 16;
  public static final String DEFAULT_PUBLISH_USERNAME = "aquacare-relay";

  private static final Logger LOGGER = LoggerFactory.getLogger(CameraProperties.class);

  private final String publicBaseUrl;
  private final byte[] signingKey;
  private final boolean allowEphemeralSecret;
  private final long tokenTtlSeconds;
  private final String publishUsername;
  private final byte[] publishSecret;

  public CameraProperties(
      @DefaultValue(DEFAULT_PUBLIC_BASE_URL) String publicBaseUrl,
      @DefaultValue("") String tokenSecret,
      @DefaultValue("false") boolean allowEphemeralSecret,
      @DefaultValue("300") long tokenTtlSeconds,
      @DefaultValue(DEFAULT_PUBLISH_USERNAME) String publishUsername,
      @DefaultValue("") String publishSecret) {
    this.publicBaseUrl = validateAndNormalizePublicBaseUrl(publicBaseUrl);
    this.allowEphemeralSecret = allowEphemeralSecret;
    this.signingKey = resolveSigningKey(tokenSecret, allowEphemeralSecret);
    if (tokenTtlSeconds < MIN_TOKEN_TTL_SECONDS || tokenTtlSeconds > MAX_TOKEN_TTL_SECONDS) {
      throw new IllegalArgumentException(
          "aquacare.camera.token-ttl-seconds must be between "
              + MIN_TOKEN_TTL_SECONDS
              + " and "
              + MAX_TOKEN_TTL_SECONDS
              + " seconds.");
    }
    this.tokenTtlSeconds = tokenTtlSeconds;
    if (publishUsername == null || publishUsername.isBlank()) {
      throw new IllegalArgumentException("aquacare.camera.publish-username must not be blank.");
    }
    this.publishUsername = publishUsername.trim();
    this.publishSecret = resolvePublishSecret(publishSecret);
  }

  public String publicBaseUrl() {
    return publicBaseUrl;
  }

  public boolean allowEphemeralSecret() {
    return allowEphemeralSecret;
  }

  public long tokenTtlSeconds() {
    return tokenTtlSeconds;
  }

  public String publishUsername() {
    return publishUsername;
  }

  public boolean isTokenSigningConfigured() {
    return signingKey != null;
  }

  public Optional<byte[]> signingKeyBytes() {
    return signingKey == null
        ? Optional.empty()
        : Optional.of(Arrays.copyOf(signingKey, signingKey.length));
  }

  public boolean isPublishConfigured() {
    return publishSecret != null;
  }

  public Optional<byte[]> publishSecretBytes() {
    return publishSecret == null
        ? Optional.empty()
        : Optional.of(Arrays.copyOf(publishSecret, publishSecret.length));
  }

  @Override
  public String toString() {
    return "CameraProperties[publicBaseUrl="
        + publicBaseUrl
        + ", tokenSigningConfigured="
        + isTokenSigningConfigured()
        + ", allowEphemeralSecret="
        + allowEphemeralSecret
        + ", tokenTtlSeconds="
        + tokenTtlSeconds
        + ", publishUsername="
        + publishUsername
        + ", publishConfigured="
        + isPublishConfigured()
        + "]";
  }

  private static String validateAndNormalizePublicBaseUrl(String rawUrl) {
    if (rawUrl == null || rawUrl.isBlank()) {
      throw new IllegalArgumentException(
          "aquacare.camera.public-base-url must be a valid HTTPS URI.");
    }
    String trimmed = rawUrl.trim();
    URI uri;
    try {
      uri = URI.create(trimmed);
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException(
          "aquacare.camera.public-base-url must be a valid HTTPS URI.", ex);
    }
    if (!uri.isAbsolute()
        || uri.getScheme() == null
        || !"https".equalsIgnoreCase(uri.getScheme())
        || !trimmed.regionMatches(true, 0, "https://", 0, 8)) {
      throw new IllegalArgumentException(
          "aquacare.camera.public-base-url must use the https scheme.");
    }
    if (uri.getHost() == null || uri.getHost().isBlank()) {
      throw new IllegalArgumentException(
          "aquacare.camera.public-base-url must include a non-blank host.");
    }
    if (uri.getRawUserInfo() != null) {
      throw new IllegalArgumentException(
          "aquacare.camera.public-base-url must not contain userinfo credentials.");
    }
    if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
      throw new IllegalArgumentException(
          "aquacare.camera.public-base-url must not contain a query string or fragment.");
    }
    String normalized = "https://" + trimmed.substring(8);
    while (normalized.endsWith("/")) {
      normalized = normalized.substring(0, normalized.length() - 1);
    }
    return normalized;
  }

  private static byte[] resolveSigningKey(String tokenSecret, boolean allowEphemeralSecret) {
    if (tokenSecret != null && !tokenSecret.isBlank()) {
      byte[] bytes = tokenSecret.getBytes(StandardCharsets.UTF_8);
      if (bytes.length < MIN_TOKEN_SECRET_BYTES) {
        throw new IllegalArgumentException(
            "aquacare.camera.token-secret must be at least "
                + MIN_TOKEN_SECRET_BYTES
                + " UTF-8 bytes when configured.");
      }
      return bytes;
    }
    if (allowEphemeralSecret) {
      byte[] ephemeral = new byte[MIN_TOKEN_SECRET_BYTES];
      new SecureRandom().nextBytes(ephemeral);
      LOGGER.warn(
          "CAMERA_TOKEN_SECRET is blank and allow-ephemeral-secret=true; generated an ephemeral "
              + "32-byte HMAC signing key. Do not enable this setting in production.");
      return ephemeral;
    }
    return null;
  }

  private static byte[] resolvePublishSecret(String publishSecret) {
    if (publishSecret == null || publishSecret.isBlank()) {
      return null;
    }
    byte[] bytes = publishSecret.getBytes(StandardCharsets.UTF_8);
    if (bytes.length < MIN_PUBLISH_SECRET_BYTES) {
      throw new IllegalArgumentException(
          "aquacare.camera.publish-secret must be at least "
              + MIN_PUBLISH_SECRET_BYTES
              + " UTF-8 bytes when configured.");
    }
    return bytes;
  }
}
