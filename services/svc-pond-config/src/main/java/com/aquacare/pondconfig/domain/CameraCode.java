package com.aquacare.pondconfig.domain;

import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * Validates and generates camera identifiers matching the OpenAPI CameraCode contract
 * ({@code ^[A-Z0-9][A-Z0-9_-]{2,63}$}) and derives MediaMTX stream paths.
 */
public final class CameraCode {

  public static final String REGEX = "^[A-Z0-9][A-Z0-9_-]{2,63}$";
  public static final String STREAM_PATH_PREFIX = "cameras/";
  private static final Pattern PATTERN = Pattern.compile(REGEX);
  private static final SecureRandom SECURE_RANDOM = new SecureRandom();
  private static final char[] HEX_CHARS = "0123456789ABCDEF".toCharArray();

  private CameraCode() {
  }

  public static boolean isValid(String candidate) {
    return candidate != null && PATTERN.matcher(candidate).matches();
  }

  public static String requireValid(String candidate) {
    if (!isValid(candidate)) {
      throw new IllegalArgumentException(
          "Mã camera phải từ 3 đến 64 ký tự chữ hoa, số, '_' hoặc '-' (ví dụ CAM-A1B2C3D4).");
    }
    return candidate;
  }

  public static String streamPathFor(String cameraCode) {
    return STREAM_PATH_PREFIX + requireValid(cameraCode);
  }

  public static String generate() {
    byte[] bytes = new byte[4];
    SECURE_RANDOM.nextBytes(bytes);
    char[] hex = new char[8];
    for (int i = 0; i < bytes.length; i++) {
      int value = bytes[i] & 0xFF;
      hex[i * 2] = HEX_CHARS[value >>> 4];
      hex[i * 2 + 1] = HEX_CHARS[value & 0x0F];
    }
    return "CAM-" + new String(hex);
  }
}
