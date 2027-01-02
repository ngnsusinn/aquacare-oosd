package com.aquacare.pondconfig.application;

import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.stereotype.Component;

/**
 * Generates cryptographically strong per-camera publish keys (256-bit entropy, URL-safe Base64
 * without padding, 43 characters).
 */
@Component
public class CameraPublishKeyGenerator {

  private static final int KEY_BYTE_LENGTH = 32;
  private final SecureRandom secureRandom = new SecureRandom();

  public String generate() {
    byte[] bytes = new byte[KEY_BYTE_LENGTH];
    secureRandom.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
