package com.aquacare.iotdevice.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration properties for RS256 JWT verification in svc-iot-device. */
@ConfigurationProperties(prefix = "aquacare.security.jwt")
public record JwtProperties(
    String publicKey, String publicKeyLocation, String jwkSetUri, String issuer) {}
