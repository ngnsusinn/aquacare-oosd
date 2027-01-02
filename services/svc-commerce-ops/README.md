# svc-commerce-ops

Dịch vụ thương mại điện tử, tồn kho gói thiết bị và quy trình vận hành cho AquaCare (`commerce_ops_schema`, cổng mặc định `8086`).

## Phạm vi đã triển khai (OOP-88 / S4-11, FR-COM-001, V-46)

- **Danh mục gói thiết bị công khai (không cần JWT):**
  - `GET /api/v1/packages`: Trả danh sách các gói phần cứng đang mở bán kèm thông số kỹ thuật (`specs`), thời hạn bảo hành (`warrantyMonths`), đơn giá VND (`unitPrice`) và tồn kho khả dụng (`stockQty`).
  - `GET /api/v1/packages/{packageId}`: Xem chi tiết một gói thiết bị.
- **Đơn hàng & giữ tồn kho nguyên tử (cần JWT):**
  - `POST /api/v1/orders` (`CUSTOMER`, bắt buộc `Idempotency-Key` UUID): Tạo đơn ở trạng thái `PENDING` (Chờ duyệt), sinh mã đơn `AQ-YYYYMMDD-NNNN`, khóa dòng gói theo thứ tự UUID (`SELECT ... FOR UPDATE`) để trừ tồn kho nguyên tử (không đặt trước, vượt tồn kho trả `409 INSUFFICIENT_STOCK`). Mọi đơn giá và tổng tiền đều do máy chủ tính từ bảng `hardware_packages`; mọi trường lạ (như `unitPrice`, `totalAmount`) đều bị từ chối với `422 VALIDATION_ERROR`.
  - `GET /api/v1/orders` (`CUSTOMER`, `ADMIN`, `WAREHOUSE`, `DELIVERY`): Trả đơn hàng mới nhất trước; `CUSTOMER` chỉ xem được đơn của chính mình.
  - `GET /api/v1/orders/{orderId}` (`CUSTOMER`, `ADMIN`, `WAREHOUSE`, `DELIVERY`): Xem chi tiết một đơn hàng; `CUSTOMER` truy cập đơn của người khác bị từ chối `403 FORBIDDEN`.
  - `POST /api/v1/orders/{orderId}/cancel` (`CUSTOMER`, `ADMIN`, bắt buộc `Idempotency-Key` UUID): Hủy đơn khi đang ở trạng thái `PENDING` và hoàn trả tồn kho nguyên tử. Hủy ở trạng thái khác trả `409 INVALID_ORDER_STATE`.

## Cơ sở dữ liệu & Flyway (`commerce_ops_schema`)

- `V1__create_commerce_ops_tables.sql`: Tạo bảng `hardware_packages`, `orders`, `order_items`, `order_idempotency_keys`, sequence `order_code_seq` và cấp quyền DML tối thiểu cho role `svc_commerce_ops`.
- `V2__seed_hardware_packages.sql`: Nạp sẵn 4 gói thiết bị AquaCare mẫu khớp 4 mô hình nuôi trong SRS (`AQ-NURSERY-BASIC`, `AQ-COMMERCIAL-PRO`, `AQ-RAS-COMPLETE`, `AQ-KOI-COMPACT`).

## Biến môi trường chính

Cấu hình chuẩn theo `services/docker-compose.java.yml` và `application.yml`:

- `SERVER_PORT` (mặc định `8086`)
- `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_SSLMODE`, `DB_USER` (`svc_commerce_ops`), `DB_PASSWORD`
- `FLYWAY_ENABLED`, `FLYWAY_HISTORY_SCHEMA` (`flyway_admin`), `FLYWAY_URL`, `FLYWAY_USER`, `FLYWAY_PASSWORD`
- `JWT_ISSUER`, `JWT_PUBLIC_KEY` / `JWT_PUBLIC_KEY_LOCATION` / `JWT_JWK_SET_URI`
