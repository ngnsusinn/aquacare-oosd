# Test Strategy — AquaCare

> Chiến lược kiểm thử áp dụng cho toàn bộ bộ **Antigravity Testing Kit** và lệnh `/tester` trên dự án AquaCare.

---

## Testing Objectives

- Phát hiện sớm lỗi nghiệp vụ, lỗi hợp đồng API/Event, lỗi bảo mật (OWASP API Top 10 / BOLA / RBAC) và lỗi giao diện ngay khi chức năng mới vừa được tạo.
- Đảm bảo 100% tính năng mới tuân thủ `contracts/openapi.yaml`, `contracts/asyncapi.yaml`, `docs/SRS.md` và chuẩn code (Checkstyle / ESLint / TypeScript strict).
- Duy trì quy trình kiểm thử tự động 1 chạm (`/tester`), không flaky, không để lại file rác trong workspace.

---

## Scope of Testing (Theo Loại Chức Năng Mới Tạo)

| Tầng kiểm thử | Áp dụng khi | Công cụ / Phương pháp |
|---------------|-------------|----------------------|
| **1. Requirements & Cross-Module Analysis** | Mọi chức năng mới | `requirements-analyzer`, `generate-cross-module-test-plan` (đối chiếu `docs/SRS.md`, `contracts/`) |
| **2. Manual Test Design (RBT)** | Mọi chức năng mới | `rbt-manual-testing` (EP, BVA, Decision Table, 15 Field Types, Non-Functional, Self-Quality Gate) |
| **3. Test Data Generation** | Mọi chức năng mới | `test-data-generator` (unique, traceable: `auto_<feature>_<tc>_<ts>`) |
| **4. Static Quality & Build** | Java / Python / Web / SQL | Maven `test-compile` + `checkstyle:check`, Python lint, `web` `typecheck` + `lint` + `build`, SQL migration review |
| **5. Contract Validation** | Thay đổi API / Event | Đối chiếu `contracts/openapi.yaml` & `contracts/asyncapi.yaml` với Controller/DTO/Outbox |
| **6. Unit & Service/Slice Tests** | Java Spring Boot / Python FastAPI | JUnit 5 / Mockito / Spring MockMvc / Pytest TestClient |
| **7. API & OWASP Security Tests** | Service có REST/HTTP endpoint | 6 chuẩn assertion + 9 hạng mục OWASP API Security trong `.agents/rules/api_rules.md` |
| **8. UI Inspection, Locator & E2E Tests** | Thay đổi trong `web/` | `ui-debug-agent` + `smart-locator-agent` + Playwright (viewport `1920x1080`, smart waits) |
| **9. Flaky Analysis & Locator Healing** | Khi có test fail/chập chờn | `flaky-test-analyzer`, `locator-healer-agent` (chỉ fix lỗi kịch bản/locator, tuyệt đối không che giấu bug thật) |

---

## Quy Tắc Báo Cáo & Trung Thực Kết Quả

- **PASS:** Chỉ đánh dấu khi lệnh/test đã thực sự chạy và pass ổn định (automation UI/API pass ít nhất 2 lần liên tiếp nếu có dấu hiệu timing).
- **FAIL:** Ghi rõ Bug Report (Severity, bước tái hiện, Expected vs Actual, file:line nghi vấn, đề xuất sửa).
- **BLOCKED / ENV_REQUIRED:** Dùng cho các ca cần môi trường ngoài (PostgreSQL/RabbitMQ/Mosquitto/Live URL chưa khởi chạy) kèm câu lệnh chạy ngay khi bật môi trường.
- **N/A:** Dùng cho tầng không liên quan tới chức năng vừa tạo (ví dụ: không chạy UI browser test cho chức năng thuần backend).

---

## Test Data Management

- Format bắt buộc: `auto_<module>_<tcId>_<timestamp>` (traceable, không dùng dữ liệu tĩnh trùng lặp).
- Không hardcode credentials thật, không đọc hoặc in bí mật từ `.env`.
- Luôn dọn dẹp dữ liệu test / file tạm sau khi chạy xong.
