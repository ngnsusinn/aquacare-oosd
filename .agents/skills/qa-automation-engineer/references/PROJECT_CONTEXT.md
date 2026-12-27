# Project Context — AquaCare

> File ngữ cảnh dự án được cấu hình sẵn cho bộ **Antigravity Testing Kit** trong workspace `aquacare-oosd`. Agent đọc file này trước khi phân tích yêu cầu, sinh test cases hoặc thực thi `/tester`.

---

## Application Overview

- **Tên ứng dụng:** AquaCare — Nền tảng IoT và Thị giác máy tính hỗ trợ giám sát, cho ăn thích ứng và quản lý thiết bị trong nuôi trồng thủy sản
- **Kiến trúc:** Event-Driven Microservices (7 services cô lập schema PostgreSQL) + Kong API Gateway + RabbitMQ (`aquacare.events`, Transactional Outbox & Choreography Saga) + Mosquitto MQTT (TLS 8883) + Web SPA React/TypeScript + Dual-MCU Firmware (STM32 + ESP32)
- **Tài liệu nguồn sự thật (Source of Truth):**
  - Hợp đồng REST API: `contracts/openapi.yaml` (OpenAPI 3.1)
  - Hợp đồng Event/MQTT: `contracts/asyncapi.yaml` (AsyncAPI 2.6)
  - Đặc tả yêu cầu: `docs/SRS.md` (26 FR, 18 NFR, ca kiểm thử `TC-*`), `docs/requirements-analysis.md`
  - Quy trình 2 repo: `docs/workflow.md`

---

## Tech Stack

- **Frontend Web (`web/`):** React 18, TypeScript 5 (`strict`), Vite 6, React Router 7, ESLint (`npm run typecheck`, `npm run lint`, `npm run build`, `npm run dev:mock`)
- **API Gateway (`infra/kong/`):** Kong Gateway 3.x (DB-less, JWT, Rate Limit, REST `/api/v1/*`, WS `/ws/v1/*`)
- **5 Microservices Java (`services/`):** Spring Boot 3.4.5, Java 21, Maven multi-module (`services/pom.xml`), Google Checkstyle (`services/checkstyle/google_checks.xml`), Spring Security (JWT RSA), Spring Data JPA, Flyway, Spring AMQP
  - `svc-common` (thư viện dùng chung)
  - `svc-identity` (`identity_schema`)
  - `svc-pond-config` (`pond_config_schema`)
  - `svc-iot-device` (`iot_device_schema`)
  - `svc-commerce-ops` (`commerce_ops_schema`)
  - `svc-notification` (`notification_schema`)
- **2 Microservices Python (`services/`):** FastAPI (Python 3.11): `svc-feeding-vision`, `svc-ai-rag`
- **Database & Messaging:** PostgreSQL 15 (7 schema cô lập, `pgvector`), RabbitMQ 3.13, Mosquitto 2.x

---

## Key Features & Modules

| Module | Vị trí | Trọng tâm kiểm thử | Priority |
|--------|--------|--------------------|----------|
| `svc-identity` | `services/svc-identity` | JWT auth, RBAC 6 vai trò, Audit Logs | High |
| `svc-pond-config` | `services/svc-pond-config` | Hồ sơ ao, gắn/gỡ MAC 1-1, `Hide` vs `Disable`, Outbox events, BOLA/IDOR ownership | High |
| `svc-iot-device` | `services/svc-iot-device` | MQTT ingestion, đồng bộ Flash, lệnh rơ-le, OTA | High |
| `svc-feeding-vision` | `services/svc-feeding-vision` | Bảng chân trị 5 biến (32 tổ hợp), Micro-bait, cho ăn khẩn cấp 2 bước | High |
| `svc-ai-rag` | `services/svc-ai-rag` | Dự báo chuỗi thời gian ML, RAG SOP + số liệu thực | Medium |
| `svc-commerce-ops` | `services/svc-commerce-ops` | Storefront, kho Serial/MAC, Saga đơn hàng, 4 cổng Staff | High |
| `svc-notification` | `services/svc-notification` | Cảnh báo đa kênh, Retry & DLQ | Medium |
| Web SPA (`web/`) | `web/` | 6 cổng phân quyền RBAC, Dashboard thẻ tùy biến, realtime telemetry | High |

---

## Quy Tắc Hai Repo (QUAN TRỌNG — `docs/workflow.md`)

- **Repo OOSD (`aquacare-oosd`):** Chứa code tính năng, tài liệu, hợp đồng. **KHÔNG** commit file test lâu dài vào `src/test/`, `tests/`, `docs/testing/` của repo OOSD (trừ khi user chủ động yêu cầu `--save-tests`).
- **Repo Test (`Aquacare-Test`):** Nhận ảnh chụp code tự động từ OOSD và lưu toàn bộ test chính thức (`src/test/`, `tests/`, `docs/testing/`).
- Khi chạy `/tester` ngay trên repo OOSD để kiểm chứng chức năng vừa tạo: chạy kiểm thử tạm/động an toàn rồi **dọn sạch file test tạm** trước khi bàn giao để giữ `git status` sạch và không vi phạm quy tắc OOSD.
