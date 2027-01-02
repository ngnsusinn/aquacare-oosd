package com.aquacare.commerceops.api;

import com.aquacare.commerceops.application.CommerceValidationException;
import com.aquacare.commerceops.application.CreateOrderCommand;
import com.aquacare.commerceops.application.CreateOrderCommand.LineRequest;
import com.aquacare.commerceops.domain.PaymentMethod;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Strict JSON parser for commerce order requests. Rejects unknown fields (including client-supplied
 * prices or totals) per V-46 and contracts/openapi.yaml v0.2.6.
 */
@Component
public class OrderRequestParser {

  private static final Set<String> CREATE_ALLOWED_FIELDS =
      Set.of(
          "items",
          "recipientName",
          "recipientPhone",
          "shippingAddress",
          "paymentMethod",
          "notes");
  private static final Set<String> ITEM_ALLOWED_FIELDS = Set.of("packageId", "quantity");
  private static final Set<String> CANCEL_ALLOWED_FIELDS = Set.of("reason");

  private static final int MAX_ITEMS = 50;
  private static final int MAX_QUANTITY = 100;
  private static final int MAX_RECIPIENT_NAME = 120;
  private static final int MAX_RECIPIENT_PHONE = 20;
  private static final int MAX_SHIPPING_ADDRESS = 500;
  private static final int MAX_NOTES = 1000;
  private static final int MAX_CANCEL_REASON = 500;
  private static final Pattern PHONE_CHAR_PATTERN = Pattern.compile("^[0-9+()\\-\\s]{9,20}$");

  private final ObjectMapper objectMapper;

  public OrderRequestParser(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  public UUID parseUuid(String raw, String fieldName) {
    if (raw == null || raw.isBlank()) {
      throw new CommerceValidationException("Thiếu trường bắt buộc '" + fieldName + "'.");
    }
    try {
      return UUID.fromString(raw.trim());
    } catch (IllegalArgumentException ex) {
      throw new CommerceValidationException(
          "Trường '" + fieldName + "' phải có định dạng UUID hợp lệ.");
    }
  }

  public CreateOrderCommand parseCreateOrder(JsonNode body) {
    if (body == null || !body.isObject()) {
      throw new CommerceValidationException("Nội dung yêu cầu tạo đơn phải là đối tượng JSON.");
    }
    rejectUnknownFields(body, CREATE_ALLOWED_FIELDS, "yêu cầu tạo đơn");

    List<LineRequest> items = parseItems(body.get("items"));
    String recipientName =
        requireNonBlankString(body.get("recipientName"), "recipientName", MAX_RECIPIENT_NAME);
    String recipientPhone = parsePhone(body.get("recipientPhone"));
    String shippingAddress =
        requireNonBlankString(
            body.get("shippingAddress"), "shippingAddress", MAX_SHIPPING_ADDRESS);
    PaymentMethod paymentMethod = parsePaymentMethod(body.get("paymentMethod"));
    String notes = parseOptionalString(body.get("notes"), "notes", MAX_NOTES);

    return new CreateOrderCommand(
        items, recipientName, recipientPhone, shippingAddress, paymentMethod, notes);
  }

  public String parseCancelReason(String rawBody) {
    if (rawBody == null || rawBody.isBlank()) {
      return null;
    }
    JsonNode node;
    try {
      node = objectMapper.readTree(rawBody);
    } catch (JsonProcessingException ex) {
      throw new CommerceValidationException("Nội dung JSON của yêu cầu hủy đơn không hợp lệ.");
    }
    if (node == null || !node.isObject()) {
      throw new CommerceValidationException("Nội dung yêu cầu hủy đơn phải là đối tượng JSON.");
    }
    rejectUnknownFields(node, CANCEL_ALLOWED_FIELDS, "yêu cầu hủy đơn");
    return parseOptionalString(node.get("reason"), "reason", MAX_CANCEL_REASON);
  }

  private List<LineRequest> parseItems(JsonNode itemsNode) {
    if (itemsNode == null || !itemsNode.isArray()) {
      throw new CommerceValidationException("Danh sách 'items' bắt buộc phải là mảng.");
    }
    if (itemsNode.isEmpty()) {
      throw new CommerceValidationException("Đơn hàng phải có ít nhất 1 gói thiết bị.");
    }
    if (itemsNode.size() > MAX_ITEMS) {
      throw new CommerceValidationException(
          "Mỗi đơn hàng chỉ hỗ trợ tối đa " + MAX_ITEMS + " dòng sản phẩm.");
    }
    List<LineRequest> result = new ArrayList<>(itemsNode.size());
    for (int i = 0; i < itemsNode.size(); i++) {
      JsonNode itemNode = itemsNode.get(i);
      if (itemNode == null || !itemNode.isObject()) {
        throw new CommerceValidationException(
            "Phần tử items[" + i + "] phải là đối tượng JSON.");
      }
      rejectUnknownFields(itemNode, ITEM_ALLOWED_FIELDS, "items[" + i + "]");

      JsonNode pkgNode = itemNode.get("packageId");
      if (pkgNode == null || !pkgNode.isTextual()) {
        throw new CommerceValidationException(
            "Thiếu hoặc sai định dạng 'packageId' tại items[" + i + "].");
      }
      UUID packageId = parseUuid(pkgNode.asText(), "items[" + i + "].packageId");

      JsonNode qtyNode = itemNode.get("quantity");
      if (qtyNode == null || !qtyNode.isIntegralNumber() || !qtyNode.canConvertToInt()) {
        throw new CommerceValidationException(
            "Trường 'quantity' tại items[" + i + "] phải là số nguyên dương.");
      }
      int qty = qtyNode.intValue();
      if (qty < 1 || qty > MAX_QUANTITY) {
        throw new CommerceValidationException(
            "Trường 'quantity' tại items[" + i + "] phải nằm trong khoảng 1 đến "
                + MAX_QUANTITY
                + ".");
      }
      result.add(new LineRequest(packageId, qty));
    }
    return result;
  }

  private String requireNonBlankString(JsonNode node, String fieldName, int maxLength) {
    if (node == null || !node.isTextual()) {
      throw new CommerceValidationException("Thiếu trường bắt buộc '" + fieldName + "'.");
    }
    String trimmed = node.asText().trim();
    if (trimmed.isEmpty()) {
      throw new CommerceValidationException("Trường '" + fieldName + "' không được để trống.");
    }
    if (trimmed.length() > maxLength) {
      throw new CommerceValidationException(
          "Trường '" + fieldName + "' không được vượt quá " + maxLength + " ký tự.");
    }
    return trimmed;
  }

  private String parsePhone(JsonNode node) {
    String phone = requireNonBlankString(node, "recipientPhone", MAX_RECIPIENT_PHONE);
    if (!PHONE_CHAR_PATTERN.matcher(phone).matches()) {
      throw new CommerceValidationException(
          "Số điện thoại người nhận không đúng định dạng hợp lệ.");
    }
    long digitCount = phone.chars().filter(Character::isDigit).count();
    if (digitCount < 9 || digitCount > 15) {
      throw new CommerceValidationException(
          "Số điện thoại người nhận phải chứa từ 9 đến 15 chữ số.");
    }
    return phone;
  }

  private PaymentMethod parsePaymentMethod(JsonNode node) {
    if (node == null || !node.isTextual()) {
      throw new CommerceValidationException(
          "Thiếu trường bắt buộc 'paymentMethod' (COD hoặc BANK_TRANSFER).");
    }
    return PaymentMethod.parse(node.asText())
        .orElseThrow(
            () ->
                new CommerceValidationException(
                    "Phương thức thanh toán chỉ hỗ trợ COD hoặc BANK_TRANSFER."));
  }

  private String parseOptionalString(JsonNode node, String fieldName, int maxLength) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isTextual()) {
      throw new CommerceValidationException("Trường '" + fieldName + "' phải là chuỗi ký tự.");
    }
    String trimmed = node.asText().trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    if (trimmed.length() > maxLength) {
      throw new CommerceValidationException(
          "Trường '" + fieldName + "' không được vượt quá " + maxLength + " ký tự.");
    }
    return trimmed;
  }

  private void rejectUnknownFields(JsonNode node, Set<String> allowed, String context) {
    Iterator<String> fieldNames = node.fieldNames();
    while (fieldNames.hasNext()) {
      String field = fieldNames.next();
      if (!allowed.contains(field)) {
        throw new CommerceValidationException(
            "Trường không được phép '" + field + "' trong " + context + ".");
      }
    }
  }
}
