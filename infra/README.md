# Hạ tầng Docker Compose – AquaCare (`infra/`)

Hạ tầng dùng chung cho toàn bộ 7 microservices và các buổi demo trong 8 tuần, gồm 3 thành phần cốt lõi:

| Service | Container | Image | Cổng mở ra host | Cổng nội bộ (`aquacare-net`) | Vai trò |
|---------|-----------|-------|-----------------|------------------------------|---------|
| `api-gateway` | `aquacare-api-gateway` | `kong:3.8` (DB-less) | `8000` (HTTP), `8443` (HTTPS/WSS) | `8100` (status) | Cổng vào duy nhất cho Web SPA (REST `/api/v1/*`, WebSocket `/ws/v1/*`), tự sinh `X-Correlation-ID` |
| `event-bus` | `aquacare-event-bus` | `rabbitmq:3.13-management-alpine` | **Không mở** | `5672` (AMQP), `15672` (Management) | Trục sự kiện bất đồng bộ, tự tạo topic exchange `aquacare.events` |
| `mqtt-broker` | `aquacare-mqtt-broker` | `eclipse-mosquitto:2.0` (custom build có `openssl`) | `8883` (MQTT over TLS 1.2+) | `1883` (MQTT nội bộ) | Broker IoT cho bo mạch ESP32 và `svc-iot-device`, bắt buộc xác thực user/pass |

> **Ràng buộc bảo mật (SRS `CON-MICRO-002`, `NFR-SEC-003`):** Web chỉ đi qua Kong; các cổng nội bộ (RabbitMQ `5672`/`15672`, Kong Admin/Status, Mosquitto `1883`) **không** mở ra máy chủ host.

---

## 1. Khởi chạy nhanh (≤ 5 lệnh)

Yêu cầu: **Docker 24+** kèm **Docker Compose v2** (`docker compose version`).

Chạy tại **thư mục gốc của repo**:

```bash
git clone https://github.com/ngnsusinn/aquacare-oosd.git
cd aquacare-oosd
cp .env.example .env
docker compose up -d
docker compose ps
```

> Khuyến nghị: sửa `RABBITMQ_DEFAULT_PASS` và `MQTT_PASSWORD` trong file `.env` trước khi chạy trên môi trường dùng chung. File `.env` đã được đưa vào `.gitignore`.

Khi thành công, `docker compose ps` hiển thị cả 3 container ở trạng thái **`(healthy)`** trong vòng ≤ 2 phút.

Nếu chạy trực tiếp file trong `infra/` từ thư mục gốc:

```bash
docker compose --env-file .env -f infra/docker-compose.yml up -d
```

---

## 2. Bảng định tuyến Kong (`infra/kong/kong.yml`)

Định tuyến khớp 1-1 với trường `x-service` trong [`contracts/openapi.yaml`](../contracts/openapi.yaml) và kênh WebSocket live:

| Đường dẫn qua Kong | Upstream nội bộ (`aquacare-net`) | Dịch vụ đích |
|--------------------|----------------------------------|--------------|
| `/api/v1/auth/*` | `http://svc-identity:8081` | `svc-identity` |
| `/api/v1/ponds`, `/api/v1/ponds/{pondId}`, `.../layout`, `.../sensors/{channel}` | `http://svc-pond-config:8082` | `svc-pond-config` |
| `/api/v1/ponds/{pondId}/telemetry`, `/api/v1/ponds/{pondId}/relays/*`, `/api/v1/devices/*` | `http://svc-iot-device:8083` | `svc-iot-device` |
| `WS/WSS /ws/v1/ponds/{pondId}/live` | `http://svc-iot-device:8083` | `svc-iot-device` |
| `/api/v1/ponds/{pondId}/feeding/*` | `http://svc-feeding-vision:8084` | `svc-feeding-vision` |
| `/api/v1/ai/*` | `http://svc-ai-rag:8085` | `svc-ai-rag` |
| `/api/v1/orders/*`, `/api/v1/warehouse/*`, `/api/v1/tickets/*` | `http://svc-commerce-ops:8086` | `svc-commerce-ops` |
| `/api/v1/alerts/*` | `http://svc-notification:8087` | `svc-notification` |

**Lưu ý phạm vi Sprint 1 (S1-02):**
- Plugin `correlation-id` tự sinh header `X-Correlation-ID` nếu client không gửi.
- Plugin JWT của Kong sẽ bổ sung ở **Sprint 2** cùng `svc-identity`.
- ACL theo địa chỉ MAC của Mosquitto nằm ở task **OOP-6**.
- MediaMTX sẽ bổ sung ở **Sprint 4**.

---

## 3. Kiểm tra nhanh sau khi khởi động

```bash
# 1. Xem trạng thái healthcheck của 3 container
docker compose ps

# 2. Kiểm tra exchange aquacare.events đã được RabbitMQ tự tạo (type: topic, durable: true)
docker compose exec event-bus rabbitmqctl list_exchanges name type durable

# 3. Kiểm tra route không tồn tại -> Kong trả 404
curl -i http://localhost:8000/api/v1/not-found

# 4. Kiểm tra route có khai báo nhưng service đích chưa chạy -> Kong trả 502/503 (không treo)
curl -i http://localhost:8000/api/v1/alerts

# 5. Kiểm tra Mosquitto TLS + xác thực từ bên trong container
docker compose exec mqtt-broker sh -c 'mosquitto_sub -h 127.0.0.1 -p 8883 --cafile /mosquitto/certs/ca.crt -u "$MQTT_USERNAME" -P "$MQTT_PASSWORD" -t "\$SYS/broker/version" -C 1 -W 3'
```

### Lấy chứng chỉ CA dev của Mosquitto (khi client ngoài host kết nối TLS `8883`)

Trên lần chạy đầu tiên, `mqtt-broker` tự sinh cặp chứng chỉ TLS dev trong volume `mosquitto-certs` (không commit khóa riêng lên Git). Để trích xuất `ca.crt` cho client ngoài host (hoặc ESP32 dev):

```bash
docker compose cp mqtt-broker:/mosquitto/certs/ca.crt ./mosquitto-ca.crt
```

---

## 4. Dừng và dọn dẹp

```bash
# Dừng container (giữ dữ liệu volume)
docker compose down

# Dừng và xóa toàn bộ volume (reset sạch như máy mới)
docker compose down -v
```
