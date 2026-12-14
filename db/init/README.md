# Khởi tạo CSDL AquaCare (7 Schema, 7 Role & `pgvector`)

Tài liệu áp dụng cho task **OOP-3 `[S1-04]`** và đồng bộ cho các task phụ thuộc (`OOP-1`, `OOP-4`, `OOP-5`, `OOP-7`).

## 1. Bản đồ 7 Schema – 7 Role – 7 Biến `.env`

Mỗi microservice kết nối runtime bằng **đúng 1 role riêng**, tuân thủ nghiêm ngặt **`SRS SW-002`** (chỉ `USAGE` trên schema của mình + `SELECT, INSERT, UPDATE, DELETE` trên bảng + `USAGE, SELECT` trên sequence; **không** có quyền `CREATE` và **không bao giờ** dùng `postgres` hay Supabase service key trong runtime):

| Microservice | Schema | DB Role (DML-only) | Biến mật khẩu `.env` | `search_path` |
|---|---|---|---|---|
| `svc-identity` | `identity_schema` | `svc_identity` | `DB_PASSWORD_IDENTITY` | `identity_schema` |
| `svc-pond-config` | `pond_config_schema` | `svc_pond_config` | `DB_PASSWORD_POND_CONFIG` | `pond_config_schema` |
| `svc-iot-device` | `iot_device_schema` | `svc_iot_device` | `DB_PASSWORD_IOT_DEVICE` | `iot_device_schema` |
| `svc-feeding-vision` | `feeding_vision_schema` | `svc_feeding_vision` | `DB_PASSWORD_FEEDING_VISION` | `feeding_vision_schema` |
| `svc-ai-rag` | `ai_rag_schema` | `svc_ai_rag` | `DB_PASSWORD_AI_RAG` | `ai_rag_schema, extensions` |
| `svc-commerce-ops` | `commerce_ops_schema` | `svc_commerce_ops` | `DB_PASSWORD_COMMERCE_OPS` | `commerce_ops_schema` |
| `svc-notification` | `notification_schema` | `svc_notification` | `DB_PASSWORD_NOTIFICATION` | `notification_schema` |

> **Cơ chế Flyway cho `OOP-4` & `OOP-7`:** Vì role runtime `svc_*` không có quyền DDL (`CREATE`), mỗi dịch vụ giữ file migration trong `services/<svc>/src/main/resources/db/migration/` và chạy Flyway ở bước migrate (qua `flyway` CLI / CI hoặc cấu hình riêng `SPRING_FLYWAY_USER` / `SPRING_FLYWAY_PASSWORD`). Nhờ `ALTER DEFAULT PRIVILEGES` trong `01-init-schemas-roles.sql`, mọi bảng và sequence mới tạo bởi Flyway tự động cấp quyền DML cho role `svc_*` tương ứng.

## 2. Chạy trên PostgreSQL 15 Docker (máy dev)

Script `db/init/01-init-schemas-roles.sql` dùng lệnh nội tại `\getenv` của `psql` 15 nên **không cần script `.sh` trung gian** (tránh lỗi CRLF trên Windows) và chạy tự động khi mount vào `/docker-entrypoint-initdb.d` của image **`pgvector/pgvector:pg15`**:

```yaml
services:
  postgres:
    image: pgvector/pgvector:pg15
    env_file:
      - .env
    volumes:
      - ./db/init:/docker-entrypoint-initdb.d:ro
```

## 3. Chạy trên Supabase PostgreSQL (Idempotent, không cần cài `psql` trên Windows)

1. Tạo file `.env.supabase` cục bộ (từ `db/init/.env.example`, đã được `.gitignore` bảo vệ), điền `DATABASE_URL` của Supabase Session Pooler cổng `5432` (`sslmode=require`) và 7 biến `DB_PASSWORD_*`.
2. Chạy script khởi tạo qua Docker `pgvector/pgvector:pg15` (chạy lại lần 2 không lỗi):

```powershell
docker run --rm --env-file .env.supabase `
  -v "${PWD}/db/init:/db/init:ro" `
  pgvector/pgvector:pg15 `
  sh -c 'psql "$(printf "%s" "$DATABASE_URL" | tr -d "\r")" -f /db/init/01-init-schemas-roles.sql'
```

## 4. Chạy Flyway V1 (`iot_device_schema.telemetry_logs`)

Migration nằm tại `services/svc-iot-device/src/main/resources/db/migration/V1__create_telemetry_logs.sql`. Khai báo `FLYWAY_URL`, `FLYWAY_USER`, `FLYWAY_PASSWORD` trong `.env.supabase` để không truyền mật khẩu trực tiếp trên dòng lệnh:

```powershell
docker run --rm --env-file .env.supabase `
  -v "${PWD}/services/svc-iot-device/src/main/resources/db/migration:/flyway/sql:ro" `
  flyway/flyway:10 `
  -schemas="iot_device_schema" `
  -defaultSchema="iot_device_schema" `
  migrate
```

Quy ước `idempotency_key` cho bản tin trực tiếp (`OOP-7`): `{mac}:{seq}:{channel_code}`.

## 5. Kiểm chứng nhanh AC #1–#5 trên Supabase

1. **Kiểm tra 7 schema, 7 role, `pgvector` và bảng `telemetry_logs` (AC #1–#3):**

```powershell
docker run --rm --env-file .env.supabase pgvector/pgvector:pg15 sh -c '
  DB_URL=$(printf "%s" "$DATABASE_URL" | tr -d "\r")
  psql "$DB_URL" -c "SELECT extname, extnamespace::regnamespace FROM pg_extension WHERE extname = '\''vector'\'';"
  psql "$DB_URL" -c "SELECT nspname FROM pg_namespace WHERE nspname LIKE '\''%_schema'\'' ORDER BY 1;"
  psql "$DB_URL" -c "SELECT rolname, rolcanlogin, rolsuper, rolinherit FROM pg_roles WHERE rolname LIKE '\''svc_%'\'' ORDER BY 1;"
  psql "$DB_URL" -c "\d iot_device_schema.telemetry_logs"
'
```

2. **Kiểm thử 2 ca lỗi AC #5 bằng role `svc_iot_device` (trên Supabase Supavisor Pooler dùng user `svc_iot_device.<project-ref>`):**

```powershell
docker run --rm --env-file .env.supabase pgvector/pgvector:pg15 sh -c '
  IOT_URL="postgresql://svc_iot_device.<project-ref>:$(printf "%s" "$DB_PASSWORD_IOT_DEVICE" | tr -d "\r")@<pooler-host>:5432/postgres?sslmode=require"
  psql "$IOT_URL" -c "SELECT 1 FROM identity_schema.nonexistent;" || true
  psql "$IOT_URL" -c "
    INSERT INTO iot_device_schema.telemetry_logs (device_mac, logical_pond_id, channel_code, measured_value, idempotency_key, recorded_at)
    VALUES ('\''AA:BB:CC:DD:EE:FF'\'', '\''00000000-0000-0000-0000-000000000001'\'', '\''PH'\'', 7.25, '\''AA:BB:CC:DD:EE:FF:1:PH'\'', NOW());
    INSERT INTO iot_device_schema.telemetry_logs (device_mac, logical_pond_id, channel_code, measured_value, idempotency_key, recorded_at)
    VALUES ('\''AA:BB:CC:DD:EE:FF'\'', '\''00000000-0000-0000-0000-000000000001'\'', '\''PH'\'', 7.30, '\''AA:BB:CC:DD:EE:FF:1:PH'\'', NOW());
  " || true
  psql "$(printf "%s" "$DATABASE_URL" | tr -d "\r")" -c "DELETE FROM iot_device_schema.telemetry_logs WHERE idempotency_key = '\''AA:BB:CC:DD:EE:FF:1:PH'\'';"
'
```
