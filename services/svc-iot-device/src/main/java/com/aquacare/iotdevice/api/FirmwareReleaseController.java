package com.aquacare.iotdevice.api;

import com.aquacare.common.security.AquaCareAuthorizationGuard;
import com.aquacare.common.security.AuthenticatedPrincipal;
import com.aquacare.iotdevice.application.OtaException;
import com.aquacare.iotdevice.application.OtaService;
import com.aquacare.iotdevice.domain.FirmwareRelease;
import com.aquacare.iotdevice.domain.TargetMcu;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

/**
 * API kho bản phát hành firmware {@code GET, POST /api/v1/devices/firmware-releases} (SRS
 * FR-DEV-003, NFR-SEC-003, NFR-SEC-004, OOP-57).
 */
@RestController
@RequestMapping(
    path = "/api/v1/devices/firmware-releases",
    produces = MediaType.APPLICATION_JSON_VALUE)
public class FirmwareReleaseController {

  private static final Set<String> ALLOWED_TEXT_FIELDS =
      Set.of("versionTag", "targetMcu", "releaseNotes");
  private static final Set<String> ALLOWED_FILE_FIELDS = Set.of("firmware");

  private final OtaService otaService;
  private final AquaCareAuthorizationGuard authorizationGuard;

  public FirmwareReleaseController(
      OtaService otaService, AquaCareAuthorizationGuard authorizationGuard) {
    this.otaService = otaService;
    this.authorizationGuard = authorizationGuard;
  }

  @GetMapping
  public List<OtaDtos.FirmwareReleaseResponse> listReleases(
      @RequestParam(name = "targetMcu", required = false) String rawTargetMcu) {
    TargetMcu filter = null;
    if (rawTargetMcu != null && !rawTargetMcu.isBlank()) {
      filter = parseTargetMcu(rawTargetMcu);
    }
    return otaService.listReleases(filter).stream()
        .map(OtaDtos.FirmwareReleaseResponse::from)
        .toList();
  }

  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<OtaDtos.FirmwareReleaseResponse> publishRelease(
      @RequestHeader(name = "X-Step-Up-Token", required = false) String stepUpToken,
      MultipartHttpServletRequest request,
      @AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal = authorizationGuard.requireAuthenticated(jwt);
    validateAllowedMultipartFields(request);

    String versionTag = requireSingleField(request, "versionTag");
    TargetMcu targetMcu = parseTargetMcu(requireSingleField(request, "targetMcu"));
    String releaseNotes = requireSingleField(request, "releaseNotes");
    MultipartFile firmwareFile = requireSingleFile(request, "firmware");

    if (firmwareFile.isEmpty() || firmwareFile.getSize() == 0L) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "EMPTY_FIRMWARE",
          "Tệp firmware tải lên bị rỗng.");
    }

    FirmwareRelease release;
    try (InputStream stream = firmwareFile.getInputStream()) {
      release =
          otaService.publishRelease(
              versionTag, targetMcu, releaseNotes, stream, principal, stepUpToken);
    } catch (IOException ex) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Không thể đọc nội dung tệp firmware tải lên.");
    }
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(OtaDtos.FirmwareReleaseResponse.from(release));
  }

  private static void validateAllowedMultipartFields(MultipartHttpServletRequest request) {
    for (String field : request.getParameterMap().keySet()) {
      if (!ALLOWED_TEXT_FIELDS.contains(field)) {
        throw new OtaException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "VALIDATION_ERROR",
            "Trường multipart không được hỗ trợ: '" + field + "'.");
      }
    }
    for (String field : request.getMultiFileMap().keySet()) {
      if (!ALLOWED_FILE_FIELDS.contains(field)) {
        throw new OtaException(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "VALIDATION_ERROR",
            "Tệp multipart không được hỗ trợ: '" + field + "'.");
      }
    }
  }

  private static String requireSingleField(MultipartHttpServletRequest request, String name) {
    Map<String, String[]> params = request.getParameterMap();
    String[] values = params.get(name);
    if (values == null || values.length == 0) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Thiếu trường bắt buộc: '" + name + "'.");
    }
    if (values.length > 1) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Trường '" + name + "' không được lặp lại.");
    }
    return values[0];
  }

  private static MultipartFile requireSingleFile(MultipartHttpServletRequest request, String name) {
    List<MultipartFile> files = request.getFiles(name);
    if (files == null || files.isEmpty()) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "EMPTY_FIRMWARE",
          "Thiếu tệp bắt buộc: '" + name + "'.");
    }
    if (files.size() > 1) {
      throw new OtaException(
          HttpStatus.UNPROCESSABLE_ENTITY,
          "VALIDATION_ERROR",
          "Chỉ được gửi một tệp '" + name + "'.");
    }
    return files.getFirst();
  }

  private static TargetMcu parseTargetMcu(String raw) {
    try {
      return TargetMcu.parseStrict(raw);
    } catch (IllegalArgumentException ex) {
      throw new OtaException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", ex.getMessage());
    }
  }
}
