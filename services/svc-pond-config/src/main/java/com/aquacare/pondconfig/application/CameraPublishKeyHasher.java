package com.aquacare.pondconfig.application;

import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * One-way BCrypt hasher and verifier for per-camera MediaMTX publish keys (NFR-SEC-003).
 */
@Component
public class CameraPublishKeyHasher {

  private static final int DEFAULT_BCRYPT_STRENGTH = 10;
  private static final int MAX_BCRYPT_INPUT_BYTES = 72;

  private final PasswordEncoder passwordEncoder;

  @Autowired
  public CameraPublishKeyHasher() {
    this(new BCryptPasswordEncoder(DEFAULT_BCRYPT_STRENGTH));
  }

  public CameraPublishKeyHasher(int strength) {
    this(new BCryptPasswordEncoder(strength));
  }

  public CameraPublishKeyHasher(PasswordEncoder passwordEncoder) {
    this.passwordEncoder = passwordEncoder;
  }

  public String hash(String rawKey) {
    if (rawKey == null || rawKey.isBlank()) {
      throw new IllegalArgumentException("rawKey must not be blank");
    }
    return passwordEncoder.encode(rawKey);
  }

  public boolean matches(String rawKey, String hash) {
    if (rawKey == null || rawKey.isBlank() || hash == null || hash.isBlank()) {
      return false;
    }
    if (rawKey.getBytes(StandardCharsets.UTF_8).length > MAX_BCRYPT_INPUT_BYTES) {
      return false;
    }
    return passwordEncoder.matches(rawKey, hash);
  }
}
