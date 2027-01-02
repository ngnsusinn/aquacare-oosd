package com.aquacare.iotdevice.infrastructure;

import com.aquacare.common.security.AquaCareJwtProperties;
import com.aquacare.common.security.AquaCareRole;
import com.aquacare.common.security.RsaPublicKeyLoader;
import com.aquacare.iotdevice.application.OtaException;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Xác minh {@code X-Step-Up-Token} do {@code svc-identity} phát cho thao tác nhạy cảm
 * ({@code purpose=OTA_RELEASE}, {@code token_type=STEP_UP}, {@code role=ADMIN}, khớp {@code sub}).
 * Không đăng ký thành Spring bean {@code JwtDecoder} để không ghi đè auto-config của
 * {@code svc-common}.
 */
@Component
public class StepUpTokenVerifier {

  private static final String EXPECTED_TOKEN_TYPE = "STEP_UP";
  private static final String EXPECTED_PURPOSE = "OTA_RELEASE";

  private final AquaCareJwtProperties properties;
  private final ResourceLoader resourceLoader;
  private final Clock clock;
  private volatile NimbusJwtDecoder decoder;

  @Autowired
  public StepUpTokenVerifier(
      AquaCareJwtProperties properties, ResourceLoader resourceLoader, Clock clock) {
    this.properties = properties;
    this.resourceLoader = resourceLoader;
    this.clock = clock;
  }

  public StepUpTokenVerifier(AquaCareJwtProperties properties, ResourceLoader resourceLoader) {
    this(properties, resourceLoader, Clock.systemUTC());
  }

  public void verifyOtaReleaseStepUp(String rawToken, UUID expectedUserId) {
    if (rawToken == null || rawToken.isBlank()) {
      throw new OtaException(
          HttpStatus.UNAUTHORIZED,
          "STEP_UP_REQUIRED",
          "Cần xác nhận lại mật khẩu (header X-Step-Up-Token) trước khi phát hành firmware.");
    }
    Jwt jwt;
    try {
      jwt = resolveDecoder().decode(rawToken.trim());
    } catch (JwtException ex) {
      String message = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase();
      if (message.contains("expired")) {
        throw new OtaException(
            HttpStatus.UNAUTHORIZED,
            "STEP_UP_EXPIRED",
            "Token xác nhận lại mật khẩu đã hết hạn. Vui lòng nhập lại mật khẩu.");
      }
      throw new OtaException(
          HttpStatus.UNAUTHORIZED,
          "STEP_UP_INVALID",
          "Token xác nhận lại mật khẩu không hợp lệ.");
    }

    String tokenType = jwt.getClaimAsString("token_type");
    if (!EXPECTED_TOKEN_TYPE.equals(tokenType)) {
      throw new OtaException(
          HttpStatus.UNAUTHORIZED,
          "STEP_UP_INVALID",
          "Token xác nhận lại mật khẩu không đúng loại STEP_UP.");
    }
    String purpose = jwt.getClaimAsString("purpose");
    if (!EXPECTED_PURPOSE.equals(purpose)) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "STEP_UP_PURPOSE_MISMATCH",
          "Token step-up không đúng mục đích OTA_RELEASE.");
    }
    AquaCareRole role = AquaCareRole.fromClaim(jwt.getClaimAsString("role")).orElse(null);
    if (role != AquaCareRole.ADMIN) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "FORBIDDEN",
          "Chỉ ADMIN mới được phát hành bản firmware mới.");
    }
    UUID tokenSub = parseUuid(jwt.getSubject());
    if (tokenSub == null || !tokenSub.equals(expectedUserId)) {
      throw new OtaException(
          HttpStatus.FORBIDDEN,
          "STEP_UP_SUBJECT_MISMATCH",
          "Token step-up không thuộc tài khoản đang thực hiện yêu cầu.");
    }
  }

  private NimbusJwtDecoder resolveDecoder() {
    NimbusJwtDecoder current = this.decoder;
    if (current != null) {
      return current;
    }
    synchronized (this) {
      if (this.decoder == null) {
        this.decoder = buildDecoder();
      }
      return this.decoder;
    }
  }

  private NimbusJwtDecoder buildDecoder() {
    AquaCareJwtProperties.JwtConfig jwtCfg = properties.jwtOrEmpty();
    if (!StringUtils.hasText(jwtCfg.issuer())) {
      throw new IllegalStateException(
          "JWT_ISSUER (aquacare.security.jwt.issuer) must not be blank");
    }
    NimbusJwtDecoder built;
    if (StringUtils.hasText(jwtCfg.publicKey())) {
      RSAPublicKey key = RsaPublicKeyLoader.parsePem(jwtCfg.publicKey());
      built =
          NimbusJwtDecoder.withPublicKey(key)
              .signatureAlgorithm(SignatureAlgorithm.RS256)
              .build();
    } else if (StringUtils.hasText(jwtCfg.publicKeyLocation())) {
      RSAPublicKey key =
          RsaPublicKeyLoader.loadFromLocation(jwtCfg.publicKeyLocation(), resourceLoader);
      built =
          NimbusJwtDecoder.withPublicKey(key)
              .signatureAlgorithm(SignatureAlgorithm.RS256)
              .build();
    } else {
      String jwkSetUri =
          StringUtils.hasText(jwtCfg.jwkSetUri())
              ? jwtCfg.jwkSetUri().trim()
              : "http://svc-identity:8081/.well-known/jwks.json";
      built =
          NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
              .jwsAlgorithm(SignatureAlgorithm.RS256)
              .build();
    }
    // Không dùng JwtValidators.createDefaultWithIssuer vì mặc định dung sai 60 giây.
    // Step-up token phải còn hạn nghiêm ngặt (now < exp, 0 giây skew) và bắt buộc có exp.
    built.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            List.of(new JwtIssuerValidator(jwtCfg.issuer().trim()), strictExpiryValidator())));
    return built;
  }

  private OAuth2TokenValidator<Jwt> strictExpiryValidator() {
    return jwt -> {
      Instant expiresAt = jwt.getExpiresAt();
      if (expiresAt == null) {
        return OAuth2TokenValidatorResult.failure(
            new OAuth2Error("invalid_token", "Step-up JWT missing exp claim", null));
      }
      Instant now = clock.instant();
      if (!now.isBefore(expiresAt)) {
        return OAuth2TokenValidatorResult.failure(
            new OAuth2Error("invalid_token", "Step-up JWT expired at " + expiresAt, null));
      }
      Instant notBefore = jwt.getNotBefore();
      if (notBefore != null && now.isBefore(notBefore)) {
        return OAuth2TokenValidatorResult.failure(
            new OAuth2Error("invalid_token", "Step-up JWT used before " + notBefore, null));
      }
      return OAuth2TokenValidatorResult.success();
    };
  }

  private static UUID parseUuid(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return UUID.fromString(raw.trim());
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }
}
