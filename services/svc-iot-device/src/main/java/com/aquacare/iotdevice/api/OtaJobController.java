package com.aquacare.iotdevice.api;

import com.aquacare.common.security.AquaCareAuthorizationGuard;
import com.aquacare.common.security.AuthenticatedPrincipal;
import com.aquacare.iotdevice.application.OtaException;
import com.aquacare.iotdevice.application.OtaService;
import com.aquacare.iotdevice.domain.DeviceMac;
import com.aquacare.iotdevice.domain.DeviceRuntimeState;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Iterator;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * API kích hoạt và xem tiến trình OTA, kèm xem phiên bản đang chạy của ESP32/STM32
 * ({@code /api/v1/devices/{mac}/ota-jobs}, {@code /api/v1/devices/{mac}/firmware}) (OOP-57).
 */
@RestController
@RequestMapping(path = "/api/v1/devices/{mac}", produces = MediaType.APPLICATION_JSON_VALUE)
public class OtaJobController {

  private final OtaService otaService;
  private final AquaCareAuthorizationGuard authorizationGuard;
  private final ObjectMapper json;

  public OtaJobController(
      OtaService otaService,
      AquaCareAuthorizationGuard authorizationGuard,
      ObjectMapper json) {
    this.otaService = otaService;
    this.authorizationGuard = authorizationGuard;
    this.json = json;
  }

  @PostMapping(path = "/ota-jobs", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<OtaDtos.OtaJobResponse> triggerOta(
      @PathVariable("mac") String rawMac,
      @RequestBody(required = false) byte[] rawBody,
      @AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal = authorizationGuard.requireAuthenticated(jwt);
    DeviceMac mac = parseColonMac(rawMac);
    UUID releaseId = parseReleaseIdBody(rawBody);
    OtaService.OtaJobView view = otaService.triggerOtaJob(mac, releaseId, principal);
    return ResponseEntity.status(HttpStatus.ACCEPTED).body(OtaDtos.OtaJobResponse.from(view));
  }

  @GetMapping(path = "/ota-jobs/{jobId}")
  public OtaDtos.OtaJobResponse getOtaJob(
      @PathVariable("mac") String rawMac,
      @PathVariable("jobId") String rawJobId,
      @AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal = authorizationGuard.requireAuthenticated(jwt);
    DeviceMac mac = parseColonMac(rawMac);
    UUID jobId = parseStrictUuid(rawJobId, "jobId");
    OtaService.OtaJobView view = otaService.getOtaJob(mac, jobId, principal);
    return OtaDtos.OtaJobResponse.from(view);
  }

  @GetMapping(path = "/firmware")
  public OtaDtos.DeviceFirmwareResponse getDeviceFirmware(
      @PathVariable("mac") String rawMac,
      @AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal = authorizationGuard.requireAuthenticated(jwt);
    DeviceMac mac = parseColonMac(rawMac);
    DeviceRuntimeState state = otaService.getDeviceFirmwareInfo(mac, principal);
    return OtaDtos.DeviceFirmwareResponse.from(state);
  }

  private DeviceMac parseColonMac(String rawMac) {
    try {
      return DeviceMac.parseColonFormat(rawMac);
    } catch (IllegalArgumentException ex) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Địa chỉ MAC phải đúng định dạng AA:BB:CC:DD:EE:FF viết hoa.");
    }
  }

  private UUID parseReleaseIdBody(byte[] rawBody) {
    if (rawBody == null || rawBody.length == 0) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Thiếu nội dung JSON với trường 'releaseId'.");
    }
    JsonNode root;
    try {
      root = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(rawBody);
    } catch (IOException ex) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Nội dung JSON của yêu cầu không hợp lệ.");
    }
    if (root == null || !root.isObject()) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Nội dung yêu cầu phải là JSON object.");
    }
    Iterator<String> fieldNames = root.fieldNames();
    while (fieldNames.hasNext()) {
      String field = fieldNames.next();
      if (!"releaseId".equals(field)) {
        throw new OtaException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "VALIDATION_ERROR",
            "Trường không được hỗ trợ: '" + field + "'.");
      }
    }
    JsonNode releaseNode = root.get("releaseId");
    if (releaseNode == null || !releaseNode.isTextual()) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Trường 'releaseId' là bắt buộc và phải có định dạng UUID.");
    }
    return parseStrictUuid(releaseNode.asText(), "releaseId");
  }

  private static UUID parseStrictUuid(String raw, String fieldName) {
    if (raw == null || raw.isBlank()) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Trường '" + fieldName + "' là bắt buộc.");
    }
    String trimmed = raw.trim();
    try {
      UUID parsed = UUID.fromString(trimmed);
      if (!parsed.toString().equalsIgnoreCase(trimmed)) {
        throw new IllegalArgumentException();
      }
      return parsed;
    } catch (IllegalArgumentException ex) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Trường '" + fieldName + "' phải có định dạng UUID hợp lệ.");
    }
  }
}
