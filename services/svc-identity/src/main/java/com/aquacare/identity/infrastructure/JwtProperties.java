package com.aquacare.identity.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * RS256 JWT signing, verification, and token TTL configuration.
 */
@ConfigurationProperties(prefix = "aquacare.security.jwt")
public record JwtProperties(
    String privateKey,
    String privateKeyLocation,
    String publicKey,
    String publicKeyLocation,
    String issuer,
    String keyId,
    boolean allowEphemeralKey,
    int accessTokenTtlSeconds,
    int refreshTokenTtlSeconds,
    int stepUpTokenTtlSeconds) {}
