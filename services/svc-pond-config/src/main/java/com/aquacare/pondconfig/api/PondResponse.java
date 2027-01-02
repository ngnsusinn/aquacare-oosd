package com.aquacare.pondconfig.api;

import com.aquacare.pondconfig.domain.PondType;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.UUID;

/**
 * Pond profile payload matching OpenAPI Pond schema (OOP-25, OOP-54). Omits {@code deviceMac} and
 * {@code cameraCode} when unbound.
 */
public record PondResponse(
    UUID id,
    String pondName,
    PondType pondType,
    @JsonInclude(JsonInclude.Include.NON_NULL) String deviceMac,
    @JsonInclude(JsonInclude.Include.NON_NULL) String cameraCode,
    List<SensorChannelConfigResponse> sensors,
    List<WidgetCardResponse> layout) {}
