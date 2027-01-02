package com.aquacare.commerceops.infrastructure;

import com.aquacare.commerceops.domain.Order;
import com.aquacare.commerceops.domain.OrderItem;
import com.aquacare.commerceops.domain.OrderRepository;
import com.aquacare.commerceops.domain.OrderStatus;
import com.aquacare.commerceops.domain.PaymentMethod;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * PostgreSQL JDBC repository for {@code commerce_ops_schema.orders} and {@code order_items}.
 */
@Repository
public class JdbcOrderRepository implements OrderRepository {

  private static final String SELECT_ORDER_COLUMNS =
      "SELECT id, order_code, logical_customer_id, order_status, recipient_name, "
          + "recipient_phone, shipping_address, payment_method, notes, cancel_reason, "
          + "total_amount, created_at, updated_at, cancelled_at "
          + "FROM commerce_ops_schema.orders ";

  private final JdbcTemplate jdbcTemplate;

  public JdbcOrderRepository(JdbcTemplate jdbcTemplate) {
    this.jdbcTemplate = jdbcTemplate;
  }

  @Override
  public long nextOrderSequence() {
    Long next =
        jdbcTemplate.queryForObject(
            "SELECT nextval('commerce_ops_schema.order_code_seq')", Long.class);
    return next == null ? 1L : next;
  }

  @Override
  public void insertOrder(Order order) {
    String insertOrderSql =
        "INSERT INTO commerce_ops_schema.orders ("
            + "id, order_code, logical_customer_id, order_status, recipient_name, "
            + "recipient_phone, shipping_address, payment_method, notes, cancel_reason, "
            + "total_amount, created_at, updated_at, cancelled_at"
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    jdbcTemplate.update(
        insertOrderSql,
        order.id(),
        order.orderCode(),
        order.customerId(),
        order.status().name(),
        order.recipientName(),
        order.recipientPhone(),
        order.shippingAddress(),
        order.paymentMethod().name(),
        order.notes(),
        order.cancelReason(),
        order.totalAmount(),
        Timestamp.from(order.createdAt()),
        Timestamp.from(order.updatedAt()),
        order.cancelledAt() == null ? null : Timestamp.from(order.cancelledAt()));

    String insertItemSql =
        "INSERT INTO commerce_ops_schema.order_items ("
            + "id, order_id, package_id, package_code, package_name, "
            + "unit_price, quantity, line_total"
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)";

    for (OrderItem item : order.items()) {
      jdbcTemplate.update(
          insertItemSql,
          item.id(),
          order.id(),
          item.packageId(),
          item.packageCode(),
          item.packageName(),
          item.unitPrice(),
          item.quantity(),
          item.lineTotal());
    }
  }

  @Override
  public List<Order> findAll() {
    String sql = SELECT_ORDER_COLUMNS + "ORDER BY created_at DESC, id DESC";
    List<OrderHeader> headers = jdbcTemplate.query(sql, (rs, rowNum) -> mapHeader(rs));
    return attachItems(headers);
  }

  @Override
  public List<Order> findByCustomerId(UUID customerId) {
    String sql =
        SELECT_ORDER_COLUMNS
            + "WHERE logical_customer_id = ? ORDER BY created_at DESC, id DESC";
    List<OrderHeader> headers =
        jdbcTemplate.query(sql, (rs, rowNum) -> mapHeader(rs), customerId);
    return attachItems(headers);
  }

  @Override
  public Optional<Order> findById(UUID orderId) {
    String sql = SELECT_ORDER_COLUMNS + "WHERE id = ?";
    List<OrderHeader> headers = jdbcTemplate.query(sql, (rs, rowNum) -> mapHeader(rs), orderId);
    if (headers.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(attachItems(headers).get(0));
  }

  @Override
  public Optional<Order> findByIdForUpdate(UUID orderId) {
    String sql = SELECT_ORDER_COLUMNS + "WHERE id = ? FOR UPDATE";
    List<OrderHeader> headers = jdbcTemplate.query(sql, (rs, rowNum) -> mapHeader(rs), orderId);
    if (headers.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(attachItems(headers).get(0));
  }

  @Override
  public void updateCancellation(Order cancelledOrder) {
    String sql =
        "UPDATE commerce_ops_schema.orders "
            + "SET order_status = ?, cancel_reason = ?, cancelled_at = ?, updated_at = ? "
            + "WHERE id = ?";
    jdbcTemplate.update(
        sql,
        cancelledOrder.status().name(),
        cancelledOrder.cancelReason(),
        cancelledOrder.cancelledAt() == null ? null : Timestamp.from(cancelledOrder.cancelledAt()),
        Timestamp.from(cancelledOrder.updatedAt()),
        cancelledOrder.id());
  }

  private List<Order> attachItems(List<OrderHeader> headers) {
    if (headers.isEmpty()) {
      return List.of();
    }
    Map<UUID, List<OrderItem>> itemsByOrder = new LinkedHashMap<>();
    StringBuilder placeholders = new StringBuilder();
    Object[] args = new Object[headers.size()];
    for (int i = 0; i < headers.size(); i++) {
      UUID orderId = headers.get(i).id();
      itemsByOrder.put(orderId, new ArrayList<>());
      args[i] = orderId;
      if (i > 0) {
        placeholders.append(',');
      }
      placeholders.append('?');
    }

    String itemSql =
        "SELECT id, order_id, package_id, package_code, package_name, "
            + "unit_price, quantity, line_total "
            + "FROM commerce_ops_schema.order_items "
            + "WHERE order_id IN ("
            + placeholders
            + ") ORDER BY package_code ASC, id ASC";

    jdbcTemplate.query(
        itemSql,
        rs -> {
          UUID orderId = rs.getObject("order_id", UUID.class);
          OrderItem item =
              new OrderItem(
                  rs.getObject("id", UUID.class),
                  rs.getObject("package_id", UUID.class),
                  rs.getString("package_code"),
                  rs.getString("package_name"),
                  rs.getBigDecimal("unit_price"),
                  rs.getInt("quantity"),
                  rs.getBigDecimal("line_total"));
          List<OrderItem> bucket = itemsByOrder.get(orderId);
          if (bucket != null) {
            bucket.add(item);
          }
        },
        args);

    List<Order> result = new ArrayList<>(headers.size());
    for (OrderHeader header : headers) {
      result.add(
          new Order(
              header.id(),
              header.orderCode(),
              header.customerId(),
              header.status().toState(),
              header.recipientName(),
              header.recipientPhone(),
              header.shippingAddress(),
              header.paymentMethod(),
              header.notes(),
              header.cancelReason(),
              header.totalAmount(),
              itemsByOrder.getOrDefault(header.id(), List.of()),
              header.createdAt(),
              header.updatedAt(),
              header.cancelledAt()));
    }
    return result;
  }

  private OrderHeader mapHeader(ResultSet rs) throws SQLException {
    Timestamp cancelledTs = rs.getTimestamp("cancelled_at");
    return new OrderHeader(
        rs.getObject("id", UUID.class),
        rs.getString("order_code"),
        rs.getObject("logical_customer_id", UUID.class),
        OrderStatus.valueOf(rs.getString("order_status")),
        rs.getString("recipient_name"),
        rs.getString("recipient_phone"),
        rs.getString("shipping_address"),
        PaymentMethod.valueOf(rs.getString("payment_method")),
        rs.getString("notes"),
        rs.getString("cancel_reason"),
        rs.getBigDecimal("total_amount"),
        rs.getTimestamp("created_at").toInstant(),
        rs.getTimestamp("updated_at").toInstant(),
        cancelledTs == null ? null : cancelledTs.toInstant());
  }

  private record OrderHeader(
      UUID id,
      String orderCode,
      UUID customerId,
      OrderStatus status,
      String recipientName,
      String recipientPhone,
      String shippingAddress,
      PaymentMethod paymentMethod,
      String notes,
      String cancelReason,
      java.math.BigDecimal totalAmount,
      Instant createdAt,
      Instant updatedAt,
      Instant cancelledAt) {}
}
