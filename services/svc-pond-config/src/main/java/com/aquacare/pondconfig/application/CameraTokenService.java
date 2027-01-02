package com.aquacare.pondconfig.application;

import com.aquacare.pondconfig.api.MediaAuthRequest;
import com.aquacare.pondconfig.domain.Pond;
import com.aquacare.pondconfig.domain.PondRepository;
import com.aquacare.pondconfig.infrastructure.CameraProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues short-lived HMAC-SHA256 camera playback tokens and authorizes MediaMTX external HTTP
 * authentication callbacks with live pond ownership verification (OOP-82, SRS FR-FEED-005).
 */
@Service
public class CameraTokenService {

  private static final Logger LOGGER = LoggerFactory.getLogger(CameraTokenService.class);

  private static final String HMAC_ALGORITHM = "HmacSHA256";
  private static final String HEADER_ALG = "HS256";
  private static final String HEADER_TYP = "CAM";
  private static final String TOKEN_ISSUER = "aquacare-pond-config";
  private static final String TOKEN_AUDIENCE = "mediamtx";
  private static final String TOKEN_SCOPE_READ = "read";
  private static final long MAX_IAT_FUTURE_SKEW_SECONDS = 60L;

  private static final Set<String> READ_PROTOCOLS = Set.of("webrtc", "hls");
  private static final Set<String> PUBLISH_PROTOCOLS = Set.of("rtsp", "rtmp", "srt", "webrtc");

  private static final Pattern STREAM_PATH_PATTERN =
      Pattern.compile(
          "^pond-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$");

  private static final Base64.Encoder BASE64_URL_ENCODER =
      Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder BASE64_URL_DECODER = Base64.getUrlDecoder();

  private final PondRepository pondRepository;
  private final CameraProperties properties;
  private final ObjectMapper objectMapper;
  private final Clock clock;

  public CameraTokenService(
      PondRepository pondRepository,
      CameraProperties properties,
      ObjectMapper objectMapper,
      Clock clock) {
    this.pondRepository = Objects.requireNonNull(pondRepository, "pondRepository must not be null");
    this.properties = Objects.requireNonNull(properties, "properties must not be null");
    this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    this.clock = Objects.requireNonNull(clock, "clock must not be null");
  }

  /**
   * Issues a short-lived signed viewer session for a pond owned by the caller.
   *
   * @param pondId target pond identifier
   * @param ownerUserId authenticated customer UUID
   * @return signed token, expiry instant, and HTTPS WebRTC/LL-HLS playback URLs
   */
  @Transactional(readOnly = true)
  public CameraSession issueSession(UUID pondId, UUID ownerUserId) {
    Pond pond =
        pondRepository.findById(pondId).orElseThrow(() -> new PondNotFoundException(pondId));
    if (!pond.isOwnedBy(ownerUserId)) {
      throw PondAccessDeniedException.notPondOwner();
    }
    if (!hasConfiguredCamera(pond)) {
      throw new CameraNotConfiguredException(pondId);
    }
    byte[] signingKey =
        properties.signingKeyBytes().orElseThrow(CameraServiceUnavailableException::new);

    Instant now = clock.instant();
    Instant expiresAt = now.plusSeconds(properties.tokenTtlSeconds());
    String streamPath = streamPathFor(pondId);
    String token = signToken(signingKey, ownerUserId, pondId, streamPath, now, expiresAt);

    String encodedToken = URLEncoder.encode(token, StandardCharsets.UTF_8);
    String baseUrl = properties.publicBaseUrl();
    String webRtcUrl = baseUrl + "/webrtc/" + streamPath + "/whep?token=" + encodedToken;
    String llHlsUrl = baseUrl + "/hls/" + streamPath + "/index.m3u8?token=" + encodedToken;

    if (!webRtcUrl.startsWith("https://") || !llHlsUrl.startsWith("https://")) {
      throw new IllegalStateException("Camera playback URLs must start with https://.");
    }

    return new CameraSession(token, expiresAt, webRtcUrl, llHlsUrl);
  }

  /**
   * Evaluates a MediaMTX external HTTP authentication callback.
   *
   * @param request MediaMTX webhook payload
   * @return authorization decision mapped to HTTP 200, 401, or 403
   */
  @Transactional(readOnly = true)
  public MediaAuthDecision authorizeMediaRequest(MediaAuthRequest request) {
    if (request == null || request.action() == null || request.action().isBlank()) {
      return MediaAuthDecision.FORBIDDEN;
    }
    String action = request.action().trim().toLowerCase(Locale.ROOT);
    return switch (action) {
      case "read" -> authorizeRead(request);
      case "publish" -> authorizePublish(request);
      default -> {
        LOGGER.debug("Rejected unsupported MediaMTX action: {}", action);
        yield MediaAuthDecision.FORBIDDEN;
      }
    };
  }

  private MediaAuthDecision authorizeRead(MediaAuthRequest request) {
    String protocol = normalizeLower(request.protocol());
    if (protocol == null || !READ_PROTOCOLS.contains(protocol)) {
      LOGGER.debug("Rejected camera read with disallowed protocol: {}", protocol);
      return MediaAuthDecision.FORBIDDEN;
    }

    Optional<String> tokenOpt = extractViewerToken(request);
    if (tokenOpt.isEmpty()) {
      return MediaAuthDecision.UNAUTHORIZED;
    }

    Optional<byte[]> signingKeyOpt = properties.signingKeyBytes();
    if (signingKeyOpt.isEmpty()) {
      LOGGER.warn("Rejected camera read because CAMERA_TOKEN_SECRET is not configured.");
      return MediaAuthDecision.UNAUTHORIZED;
    }

    Optional<TokenClaims> claimsOpt = verifyToken(signingKeyOpt.get(), tokenOpt.get());
    if (claimsOpt.isEmpty()) {
      return MediaAuthDecision.UNAUTHORIZED;
    }
    TokenClaims claims = claimsOpt.get();

    Optional<ParsedStreamPath> parsedPathOpt = parseStreamPath(request.path());
    if (parsedPathOpt.isEmpty()) {
      return MediaAuthDecision.FORBIDDEN;
    }
    ParsedStreamPath parsedPath = parsedPathOpt.get();
    if (!parsedPath.normalizedPath().equals(claims.path())
        || !parsedPath.pondId().equals(claims.pondId())) {
      return MediaAuthDecision.FORBIDDEN;
    }

    Optional<Pond> pondOpt = pondRepository.findById(parsedPath.pondId());
    if (pondOpt.isEmpty()) {
      return MediaAuthDecision.FORBIDDEN;
    }
    Pond pond = pondOpt.get();
    if (!pond.isOwnedBy(claims.ownerUserId()) || !hasConfiguredCamera(pond)) {
      return MediaAuthDecision.FORBIDDEN;
    }
    return MediaAuthDecision.ALLOWED;
  }

  private MediaAuthDecision authorizePublish(MediaAuthRequest request) {
    String protocol = normalizeLower(request.protocol());
    if (protocol == null || !PUBLISH_PROTOCOLS.contains(protocol)) {
      LOGGER.debug("Rejected camera publish with disallowed protocol: {}", protocol);
      return MediaAuthDecision.FORBIDDEN;
    }

    Optional<ParsedStreamPath> parsedPathOpt = parseStreamPath(request.path());
    if (parsedPathOpt.isEmpty()) {
      return MediaAuthDecision.FORBIDDEN;
    }

    Optional<byte[]> publishSecretOpt = properties.publishSecretBytes();
    if (publishSecretOpt.isEmpty()) {
      LOGGER.warn("Rejected camera publish because MEDIA_PUBLISH_SECRET is not configured.");
      return MediaAuthDecision.FORBIDDEN;
    }
    byte[] publishSecret = publishSecretOpt.get();

    if (!authenticatePublisher(request, publishSecret)) {
      return MediaAuthDecision.FORBIDDEN;
    }

    Optional<Pond> pondOpt = pondRepository.findById(parsedPathOpt.get().pondId());
    if (pondOpt.isEmpty() || !hasConfiguredCamera(pondOpt.get())) {
      return MediaAuthDecision.FORBIDDEN;
    }
    return MediaAuthDecision.ALLOWED;
  }

  private boolean authenticatePublisher(MediaAuthRequest request, byte[] publishSecret) {
    boolean userPassMatched =
        constantTimeEquals(request.user(), properties.publishUsername())
            && constantTimeEquals(request.password(), publishSecret);
    if (userPassMatched) {
      return true;
    }
    if (constantTimeEquals(request.token(), publishSecret)) {
      return true;
    }
    QueryParamExtraction publishKey = extractQueryParam(request.query(), "publishKey");
    return publishKey.hasValue() && constantTimeEquals(publishKey.value(), publishSecret);
  }

  private String signToken(
      byte[] signingKey,
      UUID ownerUserId,
      UUID pondId,
      String streamPath,
      Instant issuedAt,
      Instant expiresAt) {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", HEADER_ALG);
    header.put("typ", HEADER_TYP);

    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("iss", TOKEN_ISSUER);
    payload.put("aud", TOKEN_AUDIENCE);
    payload.put("sub", ownerUserId.toString());
    payload.put("pondId", pondId.toString());
    payload.put("path", streamPath);
    payload.put("scope", TOKEN_SCOPE_READ);
    payload.put("jti", UUID.randomUUID().toString());
    payload.put("iat", issuedAt.getEpochSecond());
    payload.put("exp", expiresAt.getEpochSecond());

    try {
      String encodedHeader =
          BASE64_URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(header));
      String encodedPayload =
          BASE64_URL_ENCODER.encodeToString(objectMapper.writeValueAsBytes(payload));
      String signingInput = encodedHeader + "." + encodedPayload;
      byte[] signature = hmacSha256(signingKey, signingInput);
      return signingInput + "." + BASE64_URL_ENCODER.encodeToString(signature);
    } catch (IOException ex) {
      throw new IllegalStateException("Failed to serialize camera session token.", ex);
    }
  }

  private Optional<TokenClaims> verifyToken(byte[] signingKey, String rawToken) {
    String[] parts = rawToken.split("\\.", -1);
    if (parts.length != 3) {
      return Optional.empty();
    }
    for (String part : parts) {
      if (part.isEmpty() || part.indexOf('=') >= 0 || containsWhitespace(part)) {
        return Optional.empty();
      }
    }

    byte[] headerBytes;
    byte[] payloadBytes;
    byte[] providedSignature;
    try {
      providedSignature = BASE64_URL_DECODER.decode(parts[2]);
      String signingInput = parts[0] + "." + parts[1];
      byte[] expectedSignature = hmacSha256(signingKey, signingInput);
      if (!MessageDigest.isEqual(expectedSignature, providedSignature)) {
        return Optional.empty();
      }
      headerBytes = BASE64_URL_DECODER.decode(parts[0]);
      payloadBytes = BASE64_URL_DECODER.decode(parts[1]);
    } catch (IllegalArgumentException ex) {
      return Optional.empty();
    }

    try {
      JsonNode header = objectMapper.readTree(headerBytes);
      if (header == null
          || !header.isObject()
          || !HEADER_ALG.equals(textClaim(header, "alg"))
          || !HEADER_TYP.equals(textClaim(header, "typ"))) {
        return Optional.empty();
      }

      JsonNode payload = objectMapper.readTree(payloadBytes);
      if (payload == null || !payload.isObject()) {
        return Optional.empty();
      }
      if (!TOKEN_ISSUER.equals(textClaim(payload, "iss"))
          || !TOKEN_AUDIENCE.equals(textClaim(payload, "aud"))
          || !TOKEN_SCOPE_READ.equals(textClaim(payload, "scope"))) {
        return Optional.empty();
      }

      UUID ownerUserId = parseUuid(textClaim(payload, "sub"));
      UUID tokenPondId = parseUuid(textClaim(payload, "pondId"));
      String tokenPath = textClaim(payload, "path");
      if (ownerUserId == null || tokenPondId == null || tokenPath == null) {
        return Optional.empty();
      }
      Optional<ParsedStreamPath> parsedTokenPath = parseStreamPath(tokenPath);
      if (parsedTokenPath.isEmpty()
          || !parsedTokenPath.get().normalizedPath().equals(tokenPath)
          || !parsedTokenPath.get().pondId().equals(tokenPondId)) {
        return Optional.empty();
      }

      Long iatSeconds = integralClaim(payload, "iat");
      Long expSeconds = integralClaim(payload, "exp");
      if (iatSeconds == null || expSeconds == null) {
        return Optional.empty();
      }
      Instant now = clock.instant();
      Instant iat = Instant.ofEpochSecond(iatSeconds);
      Instant exp = Instant.ofEpochSecond(expSeconds);
      if (iat.isAfter(now.plusSeconds(MAX_IAT_FUTURE_SKEW_SECONDS))) {
        return Optional.empty();
      }
      if (!now.isBefore(exp) || !exp.isAfter(iat)) {
        return Optional.empty();
      }

      return Optional.of(new TokenClaims(ownerUserId, tokenPondId, tokenPath));
    } catch (IOException ex) {
      return Optional.empty();
    }
  }

  private static Optional<String> extractViewerToken(MediaAuthRequest request) {
    if (request.token() != null && !request.token().isBlank()) {
      return Optional.of(request.token().trim());
    }
    QueryParamExtraction extracted = extractQueryParam(request.query(), "token");
    if (!extracted.hasValue()) {
      return Optional.empty();
    }
    return Optional.of(extracted.value().trim());
  }

  private static QueryParamExtraction extractQueryParam(String rawQuery, String paramName) {
    if (rawQuery == null || rawQuery.isBlank()) {
      return QueryParamExtraction.missing();
    }
    String query = rawQuery.startsWith("?") ? rawQuery.substring(1) : rawQuery;
    if (query.isEmpty()) {
      return QueryParamExtraction.missing();
    }

    String foundValue = null;
    boolean seen = false;
    for (String segment : query.split("&", -1)) {
      if (segment.isEmpty()) {
        continue;
      }
      int eqIndex = segment.indexOf('=');
      String rawKey = eqIndex >= 0 ? segment.substring(0, eqIndex) : segment;
      String rawVal = eqIndex >= 0 ? segment.substring(eqIndex + 1) : "";
      String decodedKey;
      String decodedVal;
      try {
        decodedKey = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
        decodedVal = URLDecoder.decode(rawVal, StandardCharsets.UTF_8);
      } catch (IllegalArgumentException ex) {
        return QueryParamExtraction.invalid();
      }
      if (paramName.equals(decodedKey)) {
        if (seen) {
          return QueryParamExtraction.invalid();
        }
        seen = true;
        foundValue = decodedVal;
      }
    }
    return seen ? QueryParamExtraction.found(foundValue) : QueryParamExtraction.missing();
  }

  private static Optional<ParsedStreamPath> parseStreamPath(String rawPath) {
    if (rawPath == null || rawPath.isEmpty() || containsWhitespace(rawPath)) {
      return Optional.empty();
    }
    String candidate = rawPath.startsWith("/") ? rawPath.substring(1) : rawPath;
    if (candidate.isEmpty()
        || candidate.contains("..")
        || candidate.indexOf('/') >= 0
        || candidate.indexOf('\\') >= 0) {
      return Optional.empty();
    }
    Matcher matcher = STREAM_PATH_PATTERN.matcher(candidate);
    if (!matcher.matches()) {
      return Optional.empty();
    }
    UUID pondId = parseUuid(matcher.group(1));
    if (pondId == null) {
      return Optional.empty();
    }
    return Optional.of(new ParsedStreamPath(candidate, pondId));
  }

  private static String streamPathFor(UUID pondId) {
    return "pond-" + pondId.toString().toLowerCase(Locale.ROOT);
  }

  private static boolean hasConfiguredCamera(Pond pond) {
    return pond.getCameraStreamUrl() != null && !pond.getCameraStreamUrl().isBlank();
  }

  private static byte[] hmacSha256(byte[] key, String input) {
    try {
      Mac mac = Mac.getInstance(HMAC_ALGORITHM);
      mac.init(new SecretKeySpec(key, HMAC_ALGORITHM));
      return mac.doFinal(input.getBytes(StandardCharsets.US_ASCII));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("HMAC-SHA256 signing failed.", ex);
    }
  }

  private static boolean constantTimeEquals(String provided, byte[] expected) {
    if (provided == null || provided.isEmpty() || expected == null || expected.length == 0) {
      return false;
    }
    return MessageDigest.isEqual(provided.getBytes(StandardCharsets.UTF_8), expected);
  }

  private static boolean constantTimeEquals(String provided, String expected) {
    if (provided == null || provided.isEmpty() || expected == null || expected.isEmpty()) {
      return false;
    }
    return MessageDigest.isEqual(
        provided.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
  }

  private static String normalizeLower(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    return raw.trim().toLowerCase(Locale.ROOT);
  }

  private static boolean containsWhitespace(String value) {
    for (int i = 0; i < value.length(); i++) {
      if (Character.isWhitespace(value.charAt(i))) {
        return true;
      }
    }
    return false;
  }

  private static String textClaim(JsonNode node, String field) {
    JsonNode value = node.get(field);
    return value != null && value.isTextual() ? value.asText() : null;
  }

  private static Long integralClaim(JsonNode node, String field) {
    JsonNode value = node.get(field);
    return value != null && value.isIntegralNumber() ? value.longValue() : null;
  }

  private static UUID parseUuid(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return UUID.fromString(raw);
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  private record TokenClaims(UUID ownerUserId, UUID pondId, String path) {}

  private record ParsedStreamPath(String normalizedPath, UUID pondId) {}

  private record QueryParamExtraction(boolean malformedOrDuplicate, String value) {

    static QueryParamExtraction missing() {
      return new QueryParamExtraction(false, null);
    }

    static QueryParamExtraction invalid() {
      return new QueryParamExtraction(true, null);
    }

    static QueryParamExtraction found(String value) {
      return new QueryParamExtraction(false, value);
    }

    boolean hasValue() {
      return !malformedOrDuplicate && value != null && !value.isBlank();
    }
  }
}
