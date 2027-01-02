package com.aquacare.iotdevice.api;

import com.aquacare.iotdevice.application.OtaException;
import com.aquacare.iotdevice.application.OtaService;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Endpoint tải gói firmware đã ký cho bo mạch không có JWT: xác thực bằng mã HMAC có hạn trong
 * {@code ?token=...} và hỗ trợ tải tiếp qua {@code Range} / {@code 206 Partial Content} (RFC 9110,
 * FR-DEV-003, NFR-SEC-003, OOP-57).
 */
@RestController
@RequestMapping("/api/v1/devices/firmware-downloads/{releaseId}")
public class FirmwareDownloadController {

  private static final int STREAM_BUFFER_SIZE = 8192;
  private static final String HEADER_SHA256 = "X-Firmware-Sha256";

  private final OtaService otaService;

  public FirmwareDownloadController(OtaService otaService) {
    this.otaService = otaService;
  }

  private record ByteRange(long start, long end) {
    long length() {
      return end - start + 1L;
    }
  }

  @RequestMapping(method = RequestMethod.HEAD)
  public ResponseEntity<Void> headFirmware(
      @PathVariable("releaseId") String rawReleaseId,
      @RequestParam(name = "token", required = false) String token) {
    UUID releaseId = parseReleaseId(rawReleaseId);
    OtaService.FirmwareDownloadHandle handle = otaService.prepareFirmwareDownload(releaseId, token);
    HttpHeaders headers = baseHeaders(handle);
    headers.setContentLength(handle.sizeBytes());
    return new ResponseEntity<>(headers, HttpStatus.OK);
  }

  @GetMapping
  public ResponseEntity<StreamingResponseBody> downloadFirmware(
      @PathVariable("releaseId") String rawReleaseId,
      @RequestParam(name = "token", required = false) String token,
      @RequestHeader(name = HttpHeaders.RANGE, required = false) String rangeHeader) {
    UUID releaseId = parseReleaseId(rawReleaseId);
    OtaService.FirmwareDownloadHandle handle = otaService.prepareFirmwareDownload(releaseId, token);
    long total = handle.sizeBytes();

    if (rangeHeader == null || rangeHeader.isBlank()) {
      HttpHeaders headers = baseHeaders(handle);
      headers.setContentLength(total);
      StreamingResponseBody body = output -> streamRange(handle, 0L, total - 1L, output);
      return new ResponseEntity<>(body, headers, HttpStatus.OK);
    }

    ByteRange range = parseSingleByteRange(rangeHeader, total);
    if (range == null) {
      // Ném OtaException để giữ kiểu trả về StreamingResponseBody cho luồng 200/206 và vẫn trả
      // JSON Error + header Content-Range chuẩn RFC 9110 / OpenAPI 0.2.6 qua exception handler.
      throw new OtaException(
          HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE,
          "RANGE_NOT_SATISFIABLE",
          "Khoảng byte yêu cầu không hợp lệ hoặc vượt kích thước tệp firmware.",
          Map.of(
              HttpHeaders.CONTENT_RANGE, "bytes */" + total,
              HttpHeaders.ACCEPT_RANGES, "bytes",
              HttpHeaders.CACHE_CONTROL, "no-store",
              "X-Content-Type-Options", "nosniff"));
    }

    HttpHeaders headers = baseHeaders(handle);
    headers.set(HttpHeaders.CONTENT_RANGE, "bytes " + range.start() + "-" + range.end() + "/" + total);
    headers.setContentLength(range.length());
    StreamingResponseBody body = output -> streamRange(handle, range.start(), range.end(), output);
    return new ResponseEntity<>(body, headers, HttpStatus.PARTIAL_CONTENT);
  }

  private static HttpHeaders baseHeaders(OtaService.FirmwareDownloadHandle handle) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
    headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
    headers.set(HttpHeaders.CACHE_CONTROL, "no-store");
    headers.set("X-Content-Type-Options", "nosniff");
    headers.set(HEADER_SHA256, handle.release().sha256Checksum());
    headers.setETag("\"" + handle.release().sha256Checksum() + "\"");
    return headers;
  }

  private static void streamRange(
      OtaService.FirmwareDownloadHandle handle,
      long start,
      long end,
      java.io.OutputStream output)
      throws IOException {
    byte[] buffer = new byte[STREAM_BUFFER_SIZE];
    long remaining = end - start + 1L;
    try (FileChannel channel = FileChannel.open(handle.filePath(), StandardOpenOption.READ)) {
      channel.position(start);
      while (remaining > 0L) {
        int toRead = (int) Math.min(buffer.length, remaining);
        ByteBuffer bb = ByteBuffer.wrap(buffer, 0, toRead);
        int read = channel.read(bb);
        if (read < 0) {
          throw new IOException("Tệp firmware kết thúc sớm hơn kích thước đã ghi nhận");
        }
        output.write(buffer, 0, read);
        remaining -= read;
      }
      output.flush();
    }
  }

  private static ByteRange parseSingleByteRange(String header, long total) {
    if (total <= 0L) {
      return null;
    }
    String trimmed = header.trim();
    if (!trimmed.toLowerCase(Locale.ROOT).startsWith("bytes=")) {
      return null;
    }
    String spec = trimmed.substring("bytes=".length()).trim();
    if (spec.isEmpty() || spec.contains(",")) {
      return null;
    }
    int dash = spec.indexOf('-');
    if (dash < 0 || dash != spec.lastIndexOf('-')) {
      return null;
    }
    String startPart = spec.substring(0, dash).trim();
    String endPart = spec.substring(dash + 1).trim();
    if (startPart.isEmpty() && endPart.isEmpty()) {
      return null;
    }
    try {
      if (startPart.isEmpty()) {
        long suffix = Long.parseLong(endPart);
        if (suffix <= 0L) {
          return null;
        }
        long start = Math.max(0L, total - suffix);
        return new ByteRange(start, total - 1L);
      }
      long start = Long.parseLong(startPart);
      if (start < 0L || start >= total) {
        return null;
      }
      if (endPart.isEmpty()) {
        return new ByteRange(start, total - 1L);
      }
      long end = Long.parseLong(endPart);
      if (end < start) {
        return null;
      }
      return new ByteRange(start, Math.min(end, total - 1L));
    } catch (NumberFormatException ex) {
      return null;
    }
  }

  private static UUID parseReleaseId(String raw) {
    try {
      UUID parsed = UUID.fromString(raw.trim());
      if (!parsed.toString().equalsIgnoreCase(raw.trim())) {
        throw new IllegalArgumentException();
      }
      return parsed;
    } catch (IllegalArgumentException ex) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Tham số 'releaseId' phải có định dạng UUID hợp lệ.");
    }
  }
}
