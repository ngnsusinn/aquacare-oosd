package com.aquacare.commerceops.api;

import com.aquacare.commerceops.application.CreateOrderCommand;
import com.aquacare.commerceops.application.OrderService;
import com.aquacare.commerceops.domain.Order;
import com.aquacare.common.security.AquaCareAuthorizationGuard;
import com.aquacare.common.security.AquaCareRole;
import com.aquacare.common.security.AuthenticatedPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated order management endpoints (FR-COM-001, V-46).
 */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

  private final OrderService orderService;
  private final OrderRequestParser requestParser;
  private final AquaCareAuthorizationGuard authorizationGuard;

  public OrderController(
      OrderService orderService,
      OrderRequestParser requestParser,
      AquaCareAuthorizationGuard authorizationGuard) {
    this.orderService = orderService;
    this.requestParser = requestParser;
    this.authorizationGuard = authorizationGuard;
  }

  @GetMapping
  public List<OrderResponse> listOrders(@AuthenticationPrincipal Jwt jwt) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(
            jwt,
            AquaCareRole.CUSTOMER,
            AquaCareRole.ADMIN,
            AquaCareRole.WAREHOUSE,
            AquaCareRole.DELIVERY);
    return orderService.listOrders(principal).stream().map(OrderResponse::from).toList();
  }

  @PostMapping
  public ResponseEntity<OrderResponse> createOrder(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader(value = "Idempotency-Key", required = false) String rawIdempotencyKey,
      @RequestBody JsonNode body) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER);
    UUID idempotencyKey = requestParser.parseUuid(rawIdempotencyKey, "Idempotency-Key");
    CreateOrderCommand command = requestParser.parseCreateOrder(body);
    Order created = orderService.createOrder(principal, idempotencyKey, command);
    return ResponseEntity.status(HttpStatus.CREATED).body(OrderResponse.from(created));
  }

  @GetMapping("/{orderId}")
  public OrderResponse getOrder(
      @AuthenticationPrincipal Jwt jwt, @PathVariable("orderId") String rawOrderId) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(
            jwt,
            AquaCareRole.CUSTOMER,
            AquaCareRole.ADMIN,
            AquaCareRole.WAREHOUSE,
            AquaCareRole.DELIVERY);
    UUID orderId = requestParser.parseUuid(rawOrderId, "orderId");
    return OrderResponse.from(orderService.getOrder(principal, orderId));
  }

  @PostMapping("/{orderId}/cancel")
  public OrderResponse cancelOrder(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable("orderId") String rawOrderId,
      @RequestHeader(value = "Idempotency-Key", required = false) String rawIdempotencyKey,
      @RequestBody(required = false) String rawBody) {
    AuthenticatedPrincipal principal =
        authorizationGuard.requireAnyRole(jwt, AquaCareRole.CUSTOMER, AquaCareRole.ADMIN);
    UUID orderId = requestParser.parseUuid(rawOrderId, "orderId");
    UUID idempotencyKey = requestParser.parseUuid(rawIdempotencyKey, "Idempotency-Key");
    String reason = requestParser.parseCancelReason(rawBody);
    return OrderResponse.from(orderService.cancelOrder(principal, orderId, idempotencyKey, reason));
  }
}
