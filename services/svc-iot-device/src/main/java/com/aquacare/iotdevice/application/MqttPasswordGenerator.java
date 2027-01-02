package com.aquacare.iotdevice.application;

import java.security.SecureRandom;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Bộ sinh mật khẩu ngẫu nhiên mật mã 32 ký tự từ bảng {@code [A-Za-z0-9]} cho tài khoản MQTT thiết
 * bị (OOP-52), đảm bảo có ít nhất 1 chữ hoa, 1 chữ thường và 1 chữ số.
 */
@Component
public class MqttPasswordGenerator {

  public static final int PASSWORD_LENGTH = 32;

  private static final String UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
  private static final String LOWER = "abcdefghijklmnopqrstuvwxyz";
  private static final String DIGITS = "0123456789";
  private static final String ALL = UPPER + LOWER + DIGITS;

  private final SecureRandom secureRandom;

  @Autowired
  public MqttPasswordGenerator() {
    this(new SecureRandom());
  }

  MqttPasswordGenerator(SecureRandom secureRandom) {
    this.secureRandom = Objects.requireNonNull(secureRandom, "secureRandom must not be null");
  }

  /**
   * Sinh mảng ký tự mật khẩu dài 32 ký tự đã xáo trộn theo Fisher-Yates bằng {@link SecureRandom}.
   * Bên gọi có trách nhiệm xóa sạch mảng bằng {@code Arrays.fill(pwd, '\0')} sau khi sử dụng.
   */
  public char[] generate() {
    char[] chars = new char[PASSWORD_LENGTH];
    chars[0] = randomChar(UPPER);
    chars[1] = randomChar(LOWER);
    chars[2] = randomChar(DIGITS);
    for (int i = 3; i < PASSWORD_LENGTH; i++) {
      chars[i] = randomChar(ALL);
    }
    for (int i = chars.length - 1; i > 0; i--) {
      int j = secureRandom.nextInt(i + 1);
      char temp = chars[i];
      chars[i] = chars[j];
      chars[j] = temp;
    }
    return chars;
  }

  private char randomChar(String alphabet) {
    return alphabet.charAt(secureRandom.nextInt(alphabet.length()));
  }
}
