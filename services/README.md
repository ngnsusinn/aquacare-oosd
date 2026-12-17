# AquaCare Java Microservices Scaffold (`OOP-4` / `[S1-05]`)

Khuôn Spring Boot 3 (Java 21, Maven multi-module) dùng chung cho 5 dịch vụ nghiệp vụ, tích hợp sẵn với hạ tầng `OOP-1` (`infra/docker-compose.yml`, Kong) và CSDL 7 schema / 7 role DML-only `OOP-3` (`db/init/`):

| Service | Port (`Kong` / loopback) | DB Schema | Runtime DB Role (`OOP-3`) | Flyway History Table | Root Package (`SRS B.5.2`) |
|---|---|---|---|---|---|
| `svc-identity` | `8081` | `identity_schema` | `svc_identity` | `flyway_history_svc_identity` | `com.aquacare.identity` |
| `svc-pond-config` | `8082` | `pond_config_schema` | `svc_pond_config` | `flyway_history_svc_pond_config` | `com.aquacare.pondconfig` |
| `svc-iot-device` | `8083` | `iot_device_schema` | `svc_iot_device` | `flyway_history_svc_iot_device` | `com.aquacare.iotdevice` |
| `svc-commerce-ops` | `8086` | `commerce_ops_schema` | `svc_commerce_ops` | `flyway_history_svc_commerce_ops` | `com.aquacare.commerceops` |
| `svc-notification` | `8087` | `notification_schema` | `svc_notification` | `flyway_history_svc_notification` | `com.aquacare.notification` |

Module dùng chung `services/svc-common` cung cấp tự động cho cả 5 dịch vụ:
- **Health probes (Actuator Health Groups):**
  - `GET /health/live` → chỉ kiểm `livenessState`, trả `200 UP` kể cả khi mất kết nối DB.
  - `GET /health/ready` → kiểm `readinessState` + `db` (`SELECT 1` trên DataSource của chính dịch vụ), trả `200 UP` khi DB sẵn sàng và `503 DOWN` kèm log JSON `ERROR` rõ ràng (có `correlationId`, không lộ mật khẩu) khi không kết nối được DB.
- **Truy vết `X-Correlation-ID`:** `CorrelationIdFilter` dùng lại header `X-Correlation-ID` hợp lệ nếu có, tự sinh UUID v4 nếu thiếu/không hợp lệ, gắn vào SLF4J MDC (`correlationId`), trả lại trong response header và ghi log JSON mỗi request.
- **Structured JSON Logs (`SRS NFR-MAINT-003`):** xuất JSON (`logstash` format) có sẵn trường `service` và `correlationId`.
- **Cô lập Schema & Flyway (`OOP-3`):**
  - Runtime DataSource chỉ kết nối bằng role DML-only `svc_<service>` với `currentSchema=<service>_schema`.
  - Flyway cố định `create-schemas: false`, `baseline-on-migrate: true`, `baseline-version: 0` (để `V1__create_telemetry_logs.sql` trong `svc-iot-device` luôn được thực thi kể cả khi `flyway_admin` đã có bảng lịch sử của dịch vụ khác) và `schemas: [<service>_schema]`.
  - Khi khai báo `FLYWAY_USER`/`FLYWAY_PASSWORD` + `FLYWAY_HISTORY_SCHEMA=flyway_admin`, Flyway tự động chạy bằng role migration và ghi lịch sử vào `flyway_admin.flyway_history_svc_<service>`, không đụng schema của dịch vụ khác. Nếu chạy Flyway CLI bên ngoài, đặt `FLYWAY_ENABLED=false`.
- **Checkstyle (`SRS NFR-MAINT-002`):** kiểm tra Google Java Style tự động ở pha `validate`.
- **Dockerfile multi-stage:** build bằng `maven:3.9.9-eclipse-temurin-21-alpine`, runtime `eclipse-temurin:21-jre-alpine`, non-root user (`uid 10001`), JVM cố định `-Xmx256m`, `HEALTHCHECK` gọi `/health/ready`.

---

## 1. Build Maven cả 5 module

```bash
cd services
mvn -q package
```

Hoặc build qua Docker (không cần cài JDK 21/Maven trên host):

```bash
docker run --rm -v "${PWD}/services:/workspace" -w /workspace \
  maven:3.9.9-eclipse-temurin-21-alpine mvn -q package
```

> Lưu ý cho CI (`OOP-2`): do dùng Maven multi-module (`services/pom.xml` + `services/svc-common`), build Docker cho từng dịch vụ Java dùng `context: ./services` và `file: ./services/<svc>/Dockerfile`, ví dụ:
> `docker build -f services/svc-iot-device/Dockerfile services`

---

## 2. Chạy trong Docker Compose (từ thư mục gốc repo)

File `docker-compose.yml` ở thư mục gốc đã `include` cả `infra/docker-compose.yml` (`OOP-1`) và `services/docker-compose.java.yml` (`OOP-4`).

1. Tạo file `.env` từ `.env.example` ở thư mục gốc:

```bash
cp .env.example .env
```

2. Chọn một trong hai chế độ CSDL:

- **Chế độ A – PostgreSQL 15 cục bộ trong Docker (tự chạy bootstrap 7 schema / 7 role của `OOP-3`):**

```bash
docker compose --profile local-db up -d --build
docker compose --profile local-db ps
```

- **Chế độ B – PostgreSQL 15 trên Supabase:** sửa `DB_HOST`, `DB_SSLMODE=require`, `DB_USER_*` (`svc_<name>.<project-ref>`), `DB_PASSWORD_*` và `FLYWAY_*` trong `.env`, rồi chạy:

```bash
docker compose up -d --build
docker compose ps
```

Các cổng `8081`, `8082`, `8083`, `8086`, `8087` chỉ mở trên `127.0.0.1` (loopback) để kiểm thử cục bộ; Kong truy cập nội bộ qua `http://svc-<name>:<port>` trên `aquacare-net`.

---

## 3. Kiểm tra nhanh tiêu chí nghiệm thu

```bash
# 1. Health live & ready (5 dịch vụ: 8081, 8082, 8083, 8086, 8087)
curl -i http://127.0.0.1:8083/health/live
curl -i http://127.0.0.1:8083/health/ready

# 2. X-Correlation-ID: gửi abc123 -> trả đúng abc123; không gửi -> tự sinh UUID
curl -i -H "X-Correlation-ID: abc123" http://127.0.0.1:8083/health/ready
curl -i http://127.0.0.1:8083/health/live

# 3. Kiểm tra non-root user và JVM -Xmx256m
docker exec aquacare-svc-iot-device id
docker exec aquacare-svc-iot-device tr '\0' ' ' < /proc/1/cmdline

# 4. Kiểm tra trường hợp lỗi DB không kết nối được (chế độ local-db)
docker compose --profile local-db stop postgres
curl -i -H "X-Correlation-ID: db-down-test" http://127.0.0.1:8083/health/ready  # 503 DOWN
curl -i http://127.0.0.1:8083/health/live                                       # 200 UP
docker logs --tail 20 aquacare-svc-iot-device                                   # ERROR có correlationId
docker compose --profile local-db start postgres
```
