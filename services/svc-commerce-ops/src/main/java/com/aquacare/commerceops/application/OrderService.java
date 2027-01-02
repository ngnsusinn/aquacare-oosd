package com.aquacare.commerceops.application;

import com.aquacare.commerceops.domain.HardwarePackage;
import com.aquacare.commerceops.domain.Order;
import com.aquacare.commerceops.domain.OrderIdempotencyRepository;
import com.aquacare.commerceops.domain.OrderIdempotencyRepository.IdempotencyRecord;
import com.aquacare.commerceops.domain.OrderItem;
import com.aquacare.commerceops.domain.OrderRepository;
import com.aquacare.commerceops.domain.PackageRepository;
import com.aquacare.commerceops.domain.PendingState;
import com.aquacare.common.security.AquaCareRole;
import com.aquacare.common.security.AuthenticatedPrincipal;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Application service for customer order creation, tracking, and cancellation (FR-COM-001, V-46).
 */
@Service
public class OrderService {

  private static final Logger LOGGER = LoggerFactory.getLogger(OrderService.class);
  private static final String OP_CREATE_ORDER = "CREATE_ORDER";
  private static final String OP_CANCEL_ORDER = "CANCEL_ORDER";
  private static final ZoneId VIETNAM_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
  private static final DateTimeFormatter ORDER_DATE_FMT =
      DateTimeFormatter.ofPattern("yyyyMMdd").withZone(VIETNAM_ZONE);
  private static final int MAX_LINE_QUANTITY = 100;

  private final PackageRepository packageRepository;
  private final OrderRepository orderRepository;
  private final OrderIdempotencyRepository idempotencyRepository;
  private final Clock clock;

  @Autowired
  public OrderService(
      PackageRepository packageRepository,
      OrderRepository orderRepository,
      OrderIdempotencyRepository idempotencyRepository) {
    this(packageRepository, orderRepository, idempotencyRepository, Clock.systemUTC());
  }

  public OrderService(
      PackageRepository packageRepository,
      OrderRepository orderRepository,
      OrderIdempotencyRepository idempotencyRepository,
      Clock clock) {
    this.packageRepository = packageRepository;
    this.orderRepository = orderRepository;
    this.idempotencyRepository = idempotencyRepository;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public List<Order> listOrders(AuthenticatedPrincipal principal) {
    if (principal.role() == AquaCareRole.CUSTOMER) {
      return orderRepository.findByCustomerId(principal.userId());
    }
    return orderRepository.findAll();
  }

  @Transactional(readOnly = true)
  public Order getOrder(AuthenticatedPrincipal principal, UUID orderId) {
    Order order =
        orderRepository.findById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    if (principal.role() == AquaCareRole.CUSTOMER && !principal.isOwnerOf(order.customerId())) {
      throw new AccessDeniedException("Tài khoản không phải chủ sở hữu đơn hàng này.");
    }
    return order;
  }

  /**
   * Creates a PENDING order, reserves stock atomically with row locks sorted by package UUID to
   * prevent deadlocks, and computes all prices strictly from the authoritative package catalog.
   */
  @Transactional
  public Order createOrder(
      AuthenticatedPrincipal principal, UUID idempotencyKey, CreateOrderCommand command) {
    if (principal.role() != AquaCareRole.CUSTOMER) {
      throw new AccessDeniedException("Chỉ tài khoản CUSTOMER mới được đặt mua đơn hàng.");
    }

    Map<UUID, Integer> consolidated = consolidateAndSortItems(command.items());
    String requestHash = hashCreateRequest(consolidated, command);

    idempotencyRepository.lockOperationKey(idempotencyKey, principal.userId(), OP_CREATE_ORDER);
    Optional<IdempotencyRecord> existing =
        idempotencyRepository.find(idempotencyKey, principal.userId(), OP_CREATE_ORDER);
    if (existing.isPresent()) {
      IdempotencyRecord record = existing.get();
      if (!record.requestHash().equals(requestHash)) {
        throw new IdempotencyConflictException();
      }
      return orderRepository
          .findById(record.orderId())
          .orElseThrow(() -> new OrderNotFoundException(record.orderId()));
    }

    Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
    List<OrderItem> orderItems = new ArrayList<>(consolidated.size());
    BigDecimal totalAmount = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    // Lock packages in ascending UUID order to guarantee deadlock-free concurrent reservations.
    for (Map.Entry<UUID, Integer> entry : consolidated.entrySet()) {
      UUID packageId = entry.getKey();
      int requestedQty = entry.getValue();

      HardwarePackage pkg =
          packageRepository
              .findActiveByIdForUpdate(packageId)
              .orElseThrow(() -> new PackageNotFoundException(packageId));

      if (pkg.stockQty() < requestedQty) {
        throw new InsufficientStockException(pkg.name(), requestedQty, pkg.stockQty());
      }

      boolean reserved = packageRepository.reserveStock(packageId, requestedQty, now);
      if (!reserved) {
        throw new InsufficientStockException(pkg.name(), requestedQty, pkg.stockQty());
      }

      BigDecimal unitPrice = pkg.unitPrice().setScale(2, RoundingMode.HALF_UP);
      BigDecimal lineTotal =
          unitPrice.multiply(BigDecimal.valueOf(requestedQty)).setScale(2, RoundingMode.HALF_UP);
      totalAmount = totalAmount.add(lineTotal);

      orderItems.add(
          new OrderItem(
              UUID.randomUUID(),
              pkg.id(),
              pkg.packageCode(),
              pkg.name(),
              unitPrice,
              requestedQty,
              lineTotal));
    }

    long seq = orderRepository.nextOrderSequence();
    String orderCode = formatOrderCode(now, seq);
    UUID orderId = UUID.randomUUID();

    Order order =
        new Order(
            orderId,
            orderCode,
            principal.userId(),
            PendingState.INSTANCE,
            command.recipientName(),
            command.recipientPhone(),
            command.shippingAddress(),
            command.paymentMethod(),
            command.notes(),
            null,
            totalAmount,
            orderItems,
            now,
            now,
            null);

    orderRepository.insertOrder(order);
    idempotencyRepository.save(
        idempotencyKey,
        principal.userId(),
        OP_CREATE_ORDER,
        requestHash,
        orderId,
        HttpStatus.CREATED.value());

    LOGGER.info(
        "Created order {} ({}) for customer={} items={} totalAmount={}",
        orderCode,
        orderId,
        principal.userId(),
        orderItems.size(),
        totalAmount);

    return order;
  }

  /**
   * Cancels a PENDING order and atomically restores reserved inventory. Illegal state transitions
   * return 409 INVALID_ORDER_STATE (V-46).
   */
  @Transactional
  public Order cancelOrder(
      AuthenticatedPrincipal principal, UUID orderId, UUID idempotencyKey, String cancelReason) {
    if (!principal.hasRole(AquaCareRole.CUSTOMER, AquaCareRole.ADMIN)) {
      throw new AccessDeniedException("Vai trò hiện tại không được phép hủy đơn hàng.");
    }

    String normalizedReason =
        cancelReason == null || cancelReason.isBlank() ? null : cancelReason.trim();
    String requestHash = hashCancelRequest(orderId, normalizedReason);

    idempotencyRepository.lockOperationKey(idempotencyKey, principal.userId(), OP_CANCEL_ORDER);
    Optional<IdempotencyRecord> existing =
        idempotencyRepository.find(idempotencyKey, principal.userId(), OP_CANCEL_ORDER);
    if (existing.isPresent()) {
      IdempotencyRecord record = existing.get();
      if (!record.requestHash().equals(requestHash)) {
        throw new IdempotencyConflictException();
      }
      return orderRepository
          .findById(record.orderId())
          .orElseThrow(() -> new OrderNotFoundException(record.orderId()));
    }

    Order lockedOrder =
        orderRepository
            .findByIdForUpdate(orderId)
            .orElseThrow(() -> new OrderNotFoundException(orderId));

    if (principal.role() == AquaCareRole.CUSTOMER
        && !principal.isOwnerOf(lockedOrder.customerId())) {
      throw new AccessDeniedException("Tài khoản không phải chủ sở hữu đơn hàng này.");
    }

    Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MICROS);
    Order cancelled =
        lockedOrder
            .tryCancel(normalizedReason, now)
            .orElseThrow(
                () -> new InvalidOrderStateException(lockedOrder.status(), "hủy đơn hàng"));

    // Restore stock in ascending package UUID order matching createOrder lock order.
    List<OrderItem> sortedItems = new ArrayList<>(lockedOrder.items());
    sortedItems.sort(Comparator.comparing(OrderItem::packageId));
    for (OrderItem item : sortedItems) {
      packageRepository.findActiveByIdForUpdate(item.packageId());
      packageRepository.releaseStock(item.packageId(), item.quantity(), now);
    }

    orderRepository.updateCancellation(cancelled);
    idempotencyRepository.save(
        idempotencyKey,
        principal.userId(),
        OP_CANCEL_ORDER,
        requestHash,
        orderId,
        HttpStatus.OK.value());

    LOGGER.info(
        "Cancelled order {} ({}) by actor={} role={}",
        cancelled.orderCode(),
        orderId,
        principal.userId(),
        principal.role());

    return cancelled;
  }

  private Map<UUID, Integer> consolidateAndSortItems(List<CreateOrderCommand.LineRequest> items) {
    Map<UUID, Integer> byPackage = new TreeMap<>();
    for (CreateOrderCommand.LineRequest item : items) {
      int merged = Math.addExact(byPackage.getOrDefault(item.packageId(), 0), item.quantity());
      if (merged > MAX_LINE_QUANTITY) {
        throw new CommerceValidationException(
            "Tổng số lượng cho mỗi gói thiết bị trong một đơn không được vượt quá "
                + MAX_LINE_QUANTITY
                + ".");
      }
      byPackage.put(item.packageId(), merged);
    }
    return byPackage;
  }

  private String formatOrderCode(Instant now, long seq) {
    String datePart = ORDER_DATE_FMT.format(now);
    return String.format("AQ-%s-%04d", datePart, seq);
  }

  private String hashCreateRequest(Map<UUID, Integer> items, CreateOrderCommand command) {
    StringBuilder sb = new StringBuilder();
    sb.append("CREATE|");
    for (Map.Entry<UUID, Integer> entry : items.entrySet()) {
      sb.append(entry.getKey()).append('=').append(entry.getValue()).append(';');
    }
    sb.append('|')
        .append(command.recipientName())
        .append('|')
        .append(command.recipientPhone())
        .append('|')
        .append(command.shippingAddress())
        .append('|')
        .append(command.paymentMethod().name())
        .append('|')
        .append(command.notes() == null ? "" : command.notes());
    return sha256Hex(sb.toString());
  }

  private String hashCancelRequest(UUID orderId, String normalizedReason) {
    return sha256Hex("CANCEL|" + orderId + '|' + (normalizedReason == null ? "" : normalizedReason));
  }

  private String sha256Hex(String input) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 unavailable", ex);
    }
  }
}
