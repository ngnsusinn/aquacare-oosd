package com.aquacare.iotdevice.infrastructure;

import com.aquacare.iotdevice.IotProperties;
import com.aquacare.iotdevice.application.OtaException;
import com.aquacare.iotdevice.domain.FirmwareRelease;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Xác minh chữ ký gói firmware theo định dạng {@code bin_signing.py} của {@code arduino-esp32}:
 * tệp đã ký gồm {@code <firmware_bytes><signature><0x00 padding tới 512 byte>}. Hỗ trợ RSA-PSS
 * (SHA-256, salt MAX_LENGTH) và ECDSA (SHA256withECDSA, DER). Chỉ giữ khóa công khai trên máy chủ
 * (FR-DEV-003, NFR-SEC-003).
 */
@Component
public class FirmwareSignatureVerifier {

  private static final int STREAM_BUFFER_SIZE = 8192;
  private static final int SHA256_BYTES = 32;
  private static final HexFormat HEX_LOWER = HexFormat.of();

  private final PublicKey publicKey;
  private final String signatureAlgo;

  public FirmwareSignatureVerifier(IotProperties properties, ResourceLoader resourceLoader) {
    IotProperties.Ota ota = properties.ota();
    String pem = loadConfiguredPem(ota, resourceLoader);
    if (pem == null) {
      this.publicKey = null;
      this.signatureAlgo = null;
    } else {
      this.publicKey = parsePublicKey(pem);
      this.signatureAlgo = resolveAlgorithmLabel(this.publicKey);
    }
  }

  public record VerificationResult(String sha256Hex, long sizeBytes, String signatureAlgo) {}

  /**
   * Tính SHA-256 trên toàn bộ tệp đã ký và xác minh 512 byte chữ ký ở cuối tệp theo luồng để an
   * toàn bộ nhớ trong container {@code -Xmx256m}.
   */
  public VerificationResult verifyAndHash(Path signedFile) {
    if (publicKey == null) {
      throw new OtaException(
          HttpStatus.SERVICE_UNAVAILABLE,
          "OTA_NOT_CONFIGURED",
          "Máy chủ chưa cấu hình khóa công khai xác minh firmware OTA.");
    }
    try {
      long fileSize = Files.size(signedFile);
      if (fileSize == 0L) {
        throw new OtaException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "EMPTY_FIRMWARE",
            "Tệp firmware tải lên bị rỗng.");
      }
      if (fileSize <= FirmwareRelease.SIGNATURE_TRAILER_BYTES) {
        throw new OtaException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "SIGNATURE_INVALID",
            "Tệp firmware quá nhỏ, thiếu khối chữ ký 512 byte ở cuối.");
      }

      long payloadLength = fileSize - FirmwareRelease.SIGNATURE_TRAILER_BYTES;
      byte[] trailer = new byte[FirmwareRelease.SIGNATURE_TRAILER_BYTES];
      MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
      Signature verifier = initVerifier();

      streamAndDigest(signedFile, payloadLength, sha256, verifier, trailer);
      byte[] sigBytes = extractExactSignature(trailer);
      if (!verifier.verify(sigBytes)) {
        throw new OtaException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "SIGNATURE_INVALID",
            "Chữ ký số của gói firmware không hợp lệ.");
      }
      String sha256Hex = HEX_LOWER.formatHex(sha256.digest());
      return new VerificationResult(sha256Hex, fileSize, signatureAlgo);
    } catch (OtaException ex) {
      throw ex;
    } catch (GeneralSecurityException ex) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "SIGNATURE_INVALID",
          "Chữ ký số của gói firmware không hợp lệ.");
    } catch (IOException ex) {
      throw new OtaException(
          HttpStatus.INTERNAL_SERVER_ERROR,
          "FIRMWARE_IO_ERROR",
          "Không thể đọc tệp firmware để xác minh.");
    }
  }

  private void streamAndDigest(
      Path signedFile,
      long payloadLength,
      MessageDigest sha256,
      Signature verifier,
      byte[] trailer)
      throws IOException, GeneralSecurityException {
    byte[] buffer = new byte[STREAM_BUFFER_SIZE];
    long remaining = payloadLength;
    try (FileChannel channel = FileChannel.open(signedFile, StandardOpenOption.READ)) {
      while (remaining > 0L) {
        int toRead = (int) Math.min(buffer.length, remaining);
        ByteBuffer bb = ByteBuffer.wrap(buffer, 0, toRead);
        int read = channel.read(bb);
        if (read < 0) {
          throw new OtaException(
              HttpStatus.UNPROCESSABLE_ENTITY,
              "SIGNATURE_INVALID",
              "Tệp firmware bị cắt ngắn khi xác minh.");
        }
        sha256.update(buffer, 0, read);
        verifier.update(buffer, 0, read);
        remaining -= read;
      }

      int trailerOffset = 0;
      while (trailerOffset < trailer.length) {
        ByteBuffer bb = ByteBuffer.wrap(trailer, trailerOffset, trailer.length - trailerOffset);
        int read = channel.read(bb);
        if (read < 0) {
          throw new OtaException(
              HttpStatus.UNPROCESSABLE_ENTITY,
              "SIGNATURE_INVALID",
              "Khối chữ ký firmware không đủ 512 byte.");
        }
        trailerOffset += read;
      }
      sha256.update(trailer, 0, trailer.length);
    }
  }

  private Signature initVerifier() throws GeneralSecurityException {
    if (publicKey instanceof RSAPublicKey rsaKey) {
      // Khớp bin_signing.py: RSASSA-PSS với SHA-256, MGF1(SHA-256), salt = MAX_LENGTH (RFC 8017).
      int modBits = rsaKey.getModulus().bitLength();
      int emLen = (modBits - 1 + 7) / 8;
      int maxSaltLen = emLen - SHA256_BYTES - 2;
      if (maxSaltLen < 0) {
        throw new IllegalStateException("Khóa RSA quá ngắn cho RSA-PSS SHA-256");
      }
      Signature signature = Signature.getInstance("RSASSA-PSS");
      signature.setParameter(
          new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, maxSaltLen, 1));
      signature.initVerify(rsaKey);
      return signature;
    }
    if (publicKey instanceof ECPublicKey ecKey) {
      Signature signature = Signature.getInstance("SHA256withECDSA");
      signature.initVerify(ecKey);
      return signature;
    }
    throw new IllegalStateException("Loại khóa công khai OTA không được hỗ trợ");
  }

  private byte[] extractExactSignature(byte[] trailer) {
    int sigLen;
    if (publicKey instanceof RSAPublicKey rsaKey) {
      sigLen = (rsaKey.getModulus().bitLength() + 7) / 8;
      if (sigLen > trailer.length) {
        throw new OtaException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "SIGNATURE_INVALID",
            "Độ dài chữ ký RSA vượt quá vùng đệm 512 byte.");
      }
    } else {
      sigLen = parseDerSequenceTotalLength(trailer);
    }
    for (int i = sigLen; i < trailer.length; i++) {
      if (trailer[i] != 0) {
        throw new OtaException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "SIGNATURE_INVALID",
            "Vùng đệm chữ ký chứa byte lạ khác 0x00.");
      }
    }
    return Arrays.copyOf(trailer, sigLen);
  }

  private static int parseDerSequenceTotalLength(byte[] trailer) {
    if (trailer.length < 4 || trailer[0] != 0x30) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "SIGNATURE_INVALID",
          "Chữ ký ECDSA không đúng cấu trúc ASN.1 DER.");
    }
    int lenByte = trailer[1] & 0xFF;
    int headerLen;
    int bodyLen;
    if ((lenByte & 0x80) == 0) {
      headerLen = 2;
      bodyLen = lenByte;
    } else {
      int numLenBytes = lenByte & 0x7F;
      if (numLenBytes == 0 || numLenBytes > 2 || 2 + numLenBytes > trailer.length) {
        throw new OtaException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "SIGNATURE_INVALID",
            "Độ dài DER của chữ ký ECDSA không hợp lệ.");
      }
      headerLen = 2 + numLenBytes;
      bodyLen = 0;
      for (int i = 0; i < numLenBytes; i++) {
        bodyLen = (bodyLen << 8) | (trailer[2 + i] & 0xFF);
      }
    }
    int total = headerLen + bodyLen;
    if (total <= 0 || total > trailer.length) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "SIGNATURE_INVALID",
          "Chữ ký ECDSA vượt quá kích thước trailer 512 byte.");
    }
    return total;
  }

  private static String loadConfiguredPem(IotProperties.Ota ota, ResourceLoader resourceLoader) {
    if (StringUtils.hasText(ota.signingPublicKey())) {
      return ota.signingPublicKey();
    }
    if (!StringUtils.hasText(ota.signingPublicKeyLocation())) {
      return null;
    }
    String location = ota.signingPublicKeyLocation();
    try {
      if (!location.contains(":")) {
        return Files.readString(Path.of(location), StandardCharsets.UTF_8);
      }
      Resource resource = resourceLoader.getResource(location);
      return resource.getContentAsString(StandardCharsets.UTF_8);
    } catch (IOException ex) {
      throw new IllegalStateException(
          "Không đọc được khóa công khai OTA từ OTA_SIGNING_PUBLIC_KEY_LOCATION: " + location, ex);
    }
  }

  private static PublicKey parsePublicKey(String pemContent) {
    String normalized = pemContent.replace("\\n", "\n").replace("\r", "").trim();
    String begin = "-----BEGIN PUBLIC KEY-----";
    String end = "-----END PUBLIC KEY-----";
    if (!normalized.contains(begin) || !normalized.contains(end)) {
      throw new IllegalStateException(
          "OTA_SIGNING_PUBLIC_KEY phải là PEM SubjectPublicKeyInfo hợp lệ.");
    }
    String body = normalized.replace(begin, "").replace(end, "").replaceAll("\\s+", "");
    byte[] der;
    try {
      der = Base64.getDecoder().decode(body);
    } catch (IllegalArgumentException ex) {
      throw new IllegalStateException("Nội dung Base64 của khóa công khai OTA không hợp lệ.", ex);
    }
    X509EncodedKeySpec spec = new X509EncodedKeySpec(der);
    try {
      RSAPublicKey rsaKey = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
      if (rsaKey.getModulus().bitLength() < 2048 || rsaKey.getModulus().bitLength() > 4096) {
        throw new IllegalStateException("Khóa công khai RSA OTA phải từ 2048 đến 4096 bit.");
      }
      return rsaKey;
    } catch (GeneralSecurityException ignored) {
      // Thử tiếp ECDSA P-256 / P-384.
    }
    try {
      return (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(spec);
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException(
          "Khóa công khai OTA phải là RSA (2048..4096) hoặc ECDSA (P-256/P-384).", ex);
    }
  }

  private static String resolveAlgorithmLabel(PublicKey key) {
    if (key instanceof RSAPublicKey rsaKey) {
      return "RSA-PSS-" + rsaKey.getModulus().bitLength() + "-SHA256";
    }
    if (key instanceof ECPublicKey ecKey) {
      return "ECDSA-" + ecKey.getParams().getCurve().getField().getFieldSize() + "-SHA256";
    }
    throw new IllegalStateException("Loại khóa công khai OTA không được hỗ trợ.");
  }
}
