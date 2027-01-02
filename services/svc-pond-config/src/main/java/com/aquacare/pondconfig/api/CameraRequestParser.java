package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.application.InvalidCameraCodeException;
import com.aquacare.pondconfig.application.IssueCameraCommand;
import com.aquacare.pondconfig.application.PondValidationException;
import com.aquacare.pondconfig.domain.CameraCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Validates and parses optional JSON bodies for Admin camera catalog requests
 * ({@code POST /api/v1/cameras}, OpenAPI {@code CameraCreateRequest}).
 */
@Component
public class CameraRequestParser {

  private static final int MAX_LABEL_LENGTH = 120;
  private static final Set<String> ALLOWED_CREATE_FIELDS = Set.of("cameraCode", "label");

  public IssueCameraCommand parseIssue(JsonNode body) {
    if (body == null || body.isNull()) {
      return new IssueCameraCommand(null, null);
    }
    if (!body.isObject()) {
      throw new PondValidationException("Nội dung yêu cầu phải là đối tượng JSON hợp lệ.");
    }

    for (Iterator<String> it = body.fieldNames(); it.hasNext(); ) {
      String field = it.next();
      if (!ALLOWED_CREATE_FIELDS.contains(field)) {
        throw new PondValidationException("Trường không được phép trong yêu cầu cấp camera: " + field + ".");
      }
    }

    String cameraCode = null;
    if (body.has("cameraCode") && !body.get("cameraCode").isNull()) {
      JsonNode codeNode = body.get("cameraCode");
      if (!codeNode.isTextual() || !CameraCode.isValid(codeNode.asText())) {
        throw InvalidCameraCodeException.invalidFormat();
      }
      cameraCode = codeNode.asText();
    }

    String label = null;
    if (body.has("label") && !body.get("label").isNull()) {
      JsonNode labelNode = body.get("label");
      if (!labelNode.isTextual()) {
        throw new PondValidationException("Nhãn camera (label) phải là chuỗi tối đa 120 ký tự.");
      }
      String trimmed = labelNode.asText().trim();
      if (trimmed.length() > MAX_LABEL_LENGTH) {
        throw new PondValidationException(
            "Nhãn camera (label) không được vượt quá " + MAX_LABEL_LENGTH + " ký tự.");
      }
      if (!trimmed.isEmpty()) {
        label = trimmed;
      }
    }

    return new IssueCameraCommand(cameraCode, label);
  }
}
