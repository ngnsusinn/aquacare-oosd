package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.IotProperties;
import com.aquacare.iotdevice.application.OtaException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Cấp và xác minh mã tải gói firmware không trạng thái bằng HMAC-SHA256, gắn chặt với
 * {@code (releaseId, jobId, deviceMac, exp)} để mạch không có JWT tải gói an toàn qua HTTPS
 * (FR-DEV-003, NFR-SEC-003). Không ghi token vào log.
 */
@Component
public class OtaDownloadTokenService {

  private static final int MIN_SECRET_BYTES = 32;
  private static final String HMAC_ALGO = "HmacSHA256";
  private static final Base64.Encoder B64_ENC = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();

  private final byte[] secretBytes;
  private final String publicBaseUrl;
  private final ObjectMapper json;
  private final Clock clock;

  public OtaDownloadTokenService(IotProperties properties, ObjectMapper json, Clock clock) {
    String secret = properties.ota().downloadTokenSecret();
    if (!StringUtils.hasText(secret)) {
      this.secretBytes = null;
    } else {
      byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
      if (bytes.length < MIN_SECRET_BYTES) {
        throw new IllegalStateException(
            "OTA_DOWNLOAD_TOKEN_SECRET phải dài tối thiểu " + MIN_SECRET_BYTES + " byte.");
      }
      this.secretBytes = bytes;
    }
    this.publicBaseUrl = properties.ota().downloadPublicBaseUrl();
    this.json = json;
    this.clock = clock;
  }

  public record DownloadClaims(UUID releaseId, UUID jobId, String deviceMac, Instant expiresAt) {}

  public String buildSignedDownloadUrl(
      UUID releaseId, UUID jobId, String compactMac, Instant expiresAt) {
    String token = issueToken(releaseId, jobId, compactMac, expiresAt);
    return publicBaseUrl + "/api/v1/devices/firmware-downloads/" + releaseId + "?token=" + token;
  }

  public String issueToken(UUID releaseId, UUID jobId, String compactMac, Instant expiresAt) {
    ensureConfigured();
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("r", releaseId.toString());
    payload.put("j", jobId.toString());
    payload.put("m", compactMac);
    payload.put("e", expiresAt.getEpochSecond());
    byte[] payloadBytes;
    try {
      payloadBytes = json.writeValueAsBytes(payload);
    } catch (IOException ex) {
      throw new IllegalStateException("Không tuần tự hóa được payload download token", ex);
    }
    byte[] sig = hmac(payloadBytes);
    return B64_ENC.encodeToString(payloadBytes) + "." + B64_ENC.encodeToString(sig);
  }

  public DownloadClaims verify(String rawToken) {
    ensureConfigured();
    if (rawToken == null || rawToken.isBlank()) {
      throw new OtaException(
          HttpStatus.UNAUTHORIZED, "DOWNLOAD_TOKEN_REQUIRED", "Thiếu mã tải gói firmware.");
    }
    String trimmed = rawToken.trim();
    int dot = trimmed.indexOf('.');
    if (dot <= 0 || dot != trimmed.lastIndexOf('.') || dot == trimmed.length() - 1) {
      throw invalidToken();
    }
    byte[] payloadBytes;
    byte[] providedSig;
    try {
      payloadBytes = B64_DEC.decode(trimmed.substring(0, dot));
      providedSig = B64_DEC.decode(trimmed.substring(dot + 1));
    } catch (IllegalArgumentException ex) {
      throw invalidToken();
    }
    byte[] expectedSig = hmac(payloadBytes);
    if (!MessageDigest.isEqual(expectedSig, providedSig)) {
      throw invalidToken();
    }
    JsonNode node;
    try {
      node = json.readTree(payloadBytes);
    } catch (IOException ex) {
      throw invalidToken();
    }
    if (node == null || !node.isObject() || node.size() != 4) {
      throw invalidToken();
    }
    try {
      UUID releaseId = UUID.fromString(requireText(node, "r"));
      UUID jobId = UUID.fromString(requireText(node, "j"));
      String deviceMac = requireText(node, "m");
      JsonNode expNode = node.get("e");
      if (expNode == null || !expNode.isIntegralNumber() || !expNode.canConvertToLong()) {
        throw invalidToken();
      }
      Instant expiresAt = Instant.ofEpochSecond(expNode.asLong());
      if (!expiresAt.isAfter(clock.instant())) {
        throw new OtaException(
            HttpStatus.UNAUTHORIZED,
            "DOWNLOAD_TOKEN_EXPIRED",
            "Đường dẫn tải gói firmware đã hết hạn.");
      }
      return new DownloadClaims(releaseId, jobId, deviceMac, expiresAt);
    } catch (IllegalArgumentException ex) {
      throw invalidToken();
    }
  }

  private void ensureConfigured() {
    if (secretBytes == null) {
      throw new OtaException(
          HttpStatus.SERVICE_UNAVAILABLE,
          "OTA_NOT_CONFIGURED",
          "Máy chủ chưa cấu hình bí mật ký đường dẫn tải firmware OTA.");
    }
  }

  private byte[] hmac(byte[] payload) {
    try {
      Mac mac = Mac.getInstance(HMAC_ALGO);
      mac.init(new SecretKeySpec(secretBytes, HMAC_ALGO));
      return mac.doFinal(payload);
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("Không tính được chữ ký HMAC-SHA256", ex);
    }
  }

  private static String requireText(JsonNode node, String field) {
    JsonNode val = node.get(field);
    if (val == null || !val.isTextual() || val.asText().isBlank()) {
      throw new IllegalArgumentException();
    }
    return val.asText();
  }

  private static OtaException invalidToken() {
    return new OtaException(
        HttpStatus.UNAUTHORIZED, "DOWNLOAD_TOKEN_INVALID", "Mã tải gói firmware không hợp lệ.");
  }
}
