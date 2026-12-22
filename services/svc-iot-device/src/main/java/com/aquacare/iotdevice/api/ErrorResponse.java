package com.aquacare.iotdevice.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Standard error payload matching components/schemas/Error in contracts/openapi.yaml. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ErrorResponse(String code, String message, String correlationId) {}
