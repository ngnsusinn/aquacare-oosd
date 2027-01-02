package com.aquacare.iotdevice.api;

import com.aquacare.common.security.AquaCareAuthorizationGuard;
import com.aquacare.common.security.AquaCareRole;
import com.aquacare.common.security.AuthenticatedPrincipal;
import com.aquacare.iotdevice.application.DeviceCredentialException;
import com.aquacare.iotdevice.application.DeviceCredentialService;
import com.aquacare.iotdevice.domain.DeviceMac;
import com.aquacare.iotdevice.domain.DeviceMqttCredential;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * API quản trị tài khoản MQTT động theo từng MAC thiết bị {@code
 * /api/v1/devices/{mac}/credentials} (chỉ dành cho vai trò {@code ADMIN}, OOP-52).
 */
@RestController
@RequestMapping(
    path = "/api/v1/devices/{mac}/credentials",
    produces = MediaType.APPLICATION_JSON_VALUE)
public class DeviceCredentialController {

  private final DeviceCredentialService credentialService;
  private final AquaCareAuthorizationGuard authorizationGuard;
  private final ObjectMapper json;

  public DeviceCredentialController(
      DeviceCredentialService credentialService,
      AquaCareAuthorizationGuard authorizationGuard,
      ObjectMapper json) {
    this.credentialService = credentialService;
    this.authorizationGuard = authorizationGuard;
    this.json = json;
  }

  /** Cấp mới (201 Created) hoặc cấp lại (200 OK) mật khẩu MQTT động cho thiết bị. */
  @PostMapping
  public ResponseEntity<DeviceCredentialIssuedResponse> issueOrReissueCredential(
      @PathVariable("mac") String rawMac,
      @RequestBody(required = false) byte[] rawBody,
      @AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.ADMIN);
    DeviceMac mac = parseColonMac(rawMac);
    boolean reissue = parseReissueFlag(rawBody);

    DeviceCredentialService.IssuedCredentialResult result =
        credentialService.issueOrReissueCredential(mac, reissue, principal.userId());
    HttpStatus status = result.reissued() ? HttpStatus.OK : HttpStatus.CREATED;
    return ResponseEntity.status(status)
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .header(HttpHeaders.PRAGMA, "no-cache")
        .body(DeviceCredentialIssuedResponse.from(result));
  }

  /** Thu hồi tài khoản MQTT động và vô hiệu hóa phiên kết nối hiện hành trên broker. */
  @DeleteMapping
  public ResponseEntity<DeviceCredentialResponse> revokeCredential(
      @PathVariable("mac") String rawMac, @AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.ADMIN);
    DeviceMac mac = parseColonMac(rawMac);

    DeviceMqttCredential revoked = credentialService.revokeCredential(mac, principal.userId());
    return ResponseEntity.ok(DeviceCredentialResponse.from(revoked));
  }

  /** Xem siêu dữ liệu tài khoản MQTT động hiện tại của thiết bị (không bao gồm mật khẩu). */
  @GetMapping
  public ResponseEntity<DeviceCredentialResponse> getCredential(
      @PathVariable("mac") String rawMac, @AuthenticationPrincipal Jwt jwt) {
    authorizationGuard.requireAnyRole(jwt, AquaCareRole.ADMIN);
    DeviceMac mac = parseColonMac(rawMac);

    DeviceMqttCredential credential = credentialService.getCredential(mac);
    return ResponseEntity.ok(DeviceCredentialResponse.from(credential));
  }

  private static DeviceMac parseColonMac(String rawMac) {
    try {
      return DeviceMac.parseColonFormat(rawMac);
    } catch (IllegalArgumentException ex) {
      throw new DeviceCredentialException(
          HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_MAC", ex.getMessage());
    }
  }

  private boolean parseReissueFlag(byte[] rawBody) {
    if (rawBody == null || rawBody.length == 0) {
      return false;
    }
    if (new String(rawBody, StandardCharsets.UTF_8).isBlank()) {
      return false;
    }
    JsonNode root;
    try {
      root = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(rawBody);
    } catch (IOException ex) {
      throw new DeviceCredentialException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Nội dung JSON của yêu cầu không hợp lệ.");
    }
    if (root == null || !root.isObject()) {
      throw new DeviceCredentialException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Nội dung yêu cầu phải là JSON object.");
    }
    Iterator<String> fieldNames = root.fieldNames();
    while (fieldNames.hasNext()) {
      String field = fieldNames.next();
      if (!"reissue".equals(field)) {
        throw new DeviceCredentialException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "VALIDATION_ERROR",
            "Trường không được hỗ trợ: '" + field + "'.");
      }
    }
    if (!root.has("reissue")) {
      return false;
    }
    JsonNode reissueNode = root.get("reissue");
    if (reissueNode == null || !reissueNode.isBoolean()) {
      throw new DeviceCredentialException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Trường 'reissue' phải có kiểu boolean.");
    }
    return reissueNode.asBoolean();
  }
}
