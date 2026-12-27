---
name: tester
description: >-
  Chạy toàn bộ quy trình kiểm thử và tất cả các loại test có trong bộ
  Antigravity Testing Kit trong 1 lần duy nhất cho chức năng vừa mới tạo:
  tự động nhận diện thay đổi từ git, phân tích yêu cầu & cross-module, sinh
  test cases theo RBT & test data chuẩn hóa, thực thi kiểm thử tĩnh/contract/
  unit/API/OWASP security/UI-locator, tự động phân tích flaky hoặc heal locator
  nếu phát sinh lỗi kịch bản, dọn dẹp file tạm và xuất báo cáo kiểm thử tổng hợp.
---

# /tester — Chạy Toàn Bộ Kiểm Thử Antigravity Testing Kit Trong 1 Lần

Lệnh **`/tester`** là **Master Test Orchestrator** kết hợp toàn bộ **10 core skills**, **16 workflows** và **8 bộ rules** của **Antigravity Testing Kit** thành **một lượt chạy tự động xuyên suốt (one-shot End-to-End)** cho **chức năng vừa mới tạo**.

---

## Cú Pháp Gọi Lệnh

| Cách gọi | Ý nghĩa |
|----------|---------|
| `/tester` | Tự động phát hiện chức năng vừa mới tạo (từ `git status`/`git diff` hiện tại hoặc commit mới nhất `HEAD`) và chạy toàn bộ pipeline kiểm thử 1 lần. |
| `/tester <mục tiêu>` | Chỉ định rõ chức năng/module/commit cần test (VD: `/tester svc-pond-config`, `/tester OOP-28`, `/tester web/src/features/ponds`). |
| `/tester --url <URL>` | Bổ sung địa chỉ ứng dụng hoặc Swagger/OpenAPI đang chạy (VD: `/tester --url http://localhost:5173`) để thực thi trực tiếp API & UI Browser tests. |
| `/tester --save-tests` | Lưu lại các file test tự động & báo cáo test case vào workspace (mặc định nếu phát hiện repo OOSD theo `docs/workflow.md`, chỉ chạy kiểm chứng và dọn sạch file test tạm để giữ repo sạch). |

---

## Nguyên Tắc Bắt Buộc (NON-NEGOTIABLE)

1. **Chạy 1 Lần Xuyên Suốt (One-Shot Autonomous):**
   - Thực thi đầy đủ từ **Phase 0 → Phase 5** trong một lượt duy nhất, **KHÔNG dừng lại hỏi Q&A giữa chừng** trừ khi gặp mâu thuẫn nghiệp vụ nghiêm trọng không thể tiếp tục hoặc thiếu credentials để đăng nhập môi trường live.
   - Mọi điểm mơ hồ (ambiguities) được ghi nhận rõ kèm giả định (assumption) vào mục **Rủi ro & Điểm cần làm rõ** trong báo cáo cuối cùng.
2. **An Toàn Git & Code Tính Năng:**
   - Tuân thủ `.agents/rules/testing_kit_rules.md` và `.agents/rules/testing_kit_global_rules.md`: **TUYỆT ĐỐI KHÔNG** chạy `git pull`, `git checkout`, `git merge`, `git rebase`, `git reset`. Chỉ dùng các lệnh read-only (`git status`, `git diff`, `git log`, `git show`).
   - **KHÔNG** tự ý sửa code tính năng để làm pass test, và **KHÔNG** sửa yếu assertion để che giấu lỗi thật.
3. **Trung Thực Tuyệt Đối (Zero Hallucination):**
   - Chỉ đánh dấu `PASS` cho các test case đã **thực sự thực thi** và có bằng chứng đầu ra rõ ràng.
   - Các test case chưa thể chạy do dịch vụ/DB/URL chưa bật phải ghi rõ `BLOCKED (ENV_REQUIRED)` kèm lệnh chạy lại; các tầng không áp dụng ghi rõ `N/A`.
4. **Ngôn Ngữ & Trình Bày:**
   - Giao tiếp, phân tích lỗi và xuất báo cáo hoàn toàn bằng **Tiếng Việt**, ngắn gọn, có số liệu cụ thể và đường dẫn file:line chính xác.
5. **Tôn Trọng Quy Tắc Hai Repo (`docs/workflow.md` nếu có):**
   - Nếu workspace có `docs/workflow.md` quy định repo hiện tại là repo OOSD không lưu file test cố định và user **không** truyền `--save-tests`: chạy các script/test xác minh tạm an toàn (hoặc trong thư mục scratch), thu thập đầy đủ kết quả rồi **dọn sạch file test tạm** ở Phase 5 để `git status` luôn sạch.
   - Nếu user truyền `--save-tests` hoặc đang ở repo test (`Aquacare-Test`): lưu test scripts vào đúng thư mục test chuẩn (`src/test/`, `tests/`) và lưu test cases/báo cáo vào `docs/testing/`.

---

## Quy Trình Thực Thi Toàn Diện (6 Phases — Chạy Liên Hoàn)

Trước khi bắt đầu, đọc nhanh ngữ cảnh dự án tại `.agents/skills/qa-automation-engineer/references/PROJECT_CONTEXT.md` và `.agents/skills/qa-automation-engineer/references/TEST_STRATEGY.md` (nếu có).

### Phase 0 — Tự Động Nhận Diện Chức Năng Vừa Mới Tạo (Auto Feature Discovery)

1. Xác định mục tiêu kiểm thử:
   - Nếu user truyền `<mục tiêu>` → khoanh vùng theo đối tượng đó.
   - Nếu user chỉ gõ `/tester`:
     - Chạy `git status --short` và `git diff --stat` để kiểm tra thay đổi chưa commit.
     - Nếu working tree sạch (chức năng vừa được commit) → chạy `git show --stat HEAD` và `git log -n 3 --oneline` để lấy toàn bộ danh sách file của **chức năng vừa mới tạo ở commit mới nhất**.
2. Đọc mã nguồn mới tạo/vừa sửa và các tài liệu liên quan (nếu tồn tại trong dự án):
   - Hợp đồng API/Event: `contracts/openapi.yaml`, `contracts/asyncapi.yaml` (hoặc Swagger/OpenAPI spec nếu có).
   - Tài liệu đặc tả: `docs/SRS.md`, `docs/requirements-analysis.md`, `docs/workflow.md`.
3. Tự động phân loại **các tầng kiểm thử cần kích hoạt** (Test Scope Matrix):
   - **Static / Build / Lint / SQL Migration:** Luôn kích hoạt theo tech stack của file thay đổi (Java Maven / Python FastAPI / TypeScript React / SQL).
   - **Contract Test:** Kích hoạt khi có Controller/Router/DTO/Event/Outbox/Schema hoặc chỉnh sửa `contracts/`.
   - **Unit / Domain / Service Test:** Kích hoạt khi có code nghiệp vụ (domain, application/service, parser, validator, mapper, infrastructure).
   - **API & OWASP Security Test:** Kích hoạt khi có HTTP/REST/WebSocket endpoint hoặc API client.
   - **UI / DOM / Locator / E2E Test:** Kích hoạt khi có thay đổi Frontend (`web/src/**`, HTML/CSS/TSX/Vue) hoặc user cung cấp `--url`.
   - **Cross-Module / Combinatorial Test:** Kích hoạt khi chức năng có nhiều chiều cấu hình/trạng thái hoặc đi qua nhiều module/event (VD: Outbox, RabbitMQ, RBAC, ma trận điều kiện).

---

### Phase 1 — Phân Tích Yêu Cầu, Rủi Ro & Cross-Module (`requirements-analyzer`)

- **Nạp skill:** `.agents/skills/requirements-analyzer/SKILL.md` (và tham chiếu `.agents/skills/generate-cross-module-test-plan/SKILL.md` nếu là tính năng đa chiều/đa module).
- Thực hiện:
  1. Tóm tắt **Functional Requirements & Acceptance Criteria** của chức năng mới tạo.
  2. Lập bảng **Field Specifications** cho mọi input field / request parameter / payload field / DB column mới (kiểu dữ liệu, bắt buộc/tùy chọn, min/max, regex/format, unique constraint, giá trị mặc định).
  3. Đối chiếu **1-1 với tài liệu đặc tả & hợp đồng** (`contracts/openapi.yaml`, `contracts/asyncapi.yaml`, `docs/SRS.md`): liệt kê ngay mọi sai lệch (Mismatch / Missing Endpoint / Wrong Status Code / Missing Event Field / Schema Drift) dưới dạng **Defect/Risk**.
  4. Nếu có nhiều chiều tổ hợp (dimensions) hoặc chuyển trạng thái (state machine) → lập **Decision Table / Pairwise Matrix** tối thiểu bao phủ các tổ hợp trọng yếu.

---

### Phase 2 — Thiết Kế Bộ Test Cases Toàn Diện Theo RBT (`rbt-manual-testing`)

- **Nạp skill:** `.agents/skills/rbt-manual-testing/SKILL.md` (kết hợp tốc độ **Mode QUICK** 1 lượt với phân mức rủi ro **Risk Level** của **RBT**).
- Áp dụng đồng thời các kỹ thuật chuẩn:
  - **Equivalence Partitioning (EP)** & **Boundary Value Analysis (BVA)**.
  - **Decision Table** & **State Transition** (nếu có logic đa điều kiện / chuyển trạng thái).
  - **Field-Level Validation Checklist (15 loại field):** Mỗi input field phải có tối thiểu 1 Positive TC và >= 2 Negative/Boundary TCs riêng biệt (KHÔNG gộp nhiều field vào 1 TC).
  - **Non-Functional & Security Scenarios:** Double Submit / Race Condition / Idempotency, Concurrency conflict (`409`), UTF-8 tiếng Việt / Emoji, XSS / SQLi, Auth (`401`), BOLA/IDOR & RBAC (`403`), Mass Assignment, Malformed JSON (`400`), Wrong Content-Type (`415`), Sensitive Data Exposure.
- Định dạng bảng chuẩn đầy đủ metadata:
  ```markdown
  | TC ID | Module | Risk Level | Test Scenario | Pre-Condition | Test Steps | Expected Result | Test Data | Priority | Automatable | Auto Type | Tags |
  ```
- **Chạy AI Self-Quality Gate (5 tiêu chí bắt buộc)** từ `rbt-manual-testing`:
  - Unique TC ID (`<PROJECT>_<MODULE>_TC_001`)
  - Test Steps khớp 1-1 với Expected Result
  - 100% Test Data cụ thể (không dùng từ chung chung như "dữ liệu hợp lệ")
  - Đủ độ phủ Field Validation cho mọi trường
  - Đủ metadata `Automatable`, `Auto Type`, `@Tags`

---

### Phase 3 — Sinh Bộ Test Data Chuẩn Hóa (`test-data-generator`)

- **Nạp skill:** `.agents/skills/test-data-generator/SKILL.md` (và `.agents/skills/generate-combinatorial-test-data/SKILL.md` nếu có ma trận đa chiều) + `.agents/rules/automation_rules.md`.
- Sinh dữ liệu kiểm thử **unique, deterministic, traceable** theo format:
  ```text
  auto_<feature>_<tcId>_<timestamp>
  ```
- Bao phủ đủ 4 nhóm: `positive`, `negative`, `boundary`, `edge/security` (không dùng PII thật, không hardcode credentials).

---

### Phase 4 — Thực Thi Toàn Bộ Các Tầng Kiểm Thử Tự Động

Nạp các skill & rules tương ứng trước khi chạy từng tầng:
- `.agents/skills/qa-automation-engineer/SKILL.md`
- `.agents/rules/testing_kit_rules.md`, `.agents/rules/automation_rules.md`, `.agents/rules/api_rules.md`

#### Tầng 4A — Kiểm Thử Tĩnh, Build, Lint & Contract (Luôn chạy với tầng bị ảnh hưởng)
- **Java (`services/svc-*`):**
  - Chạy biên dịch & checkstyle: `mvn -f services/pom.xml -pl <module> -am test-compile checkstyle:check` (hoặc toàn module bị ảnh hưởng).
  - Chạy toàn bộ unit/integration test hiện có (nếu có): `mvn -f services/pom.xml -pl <module> test`.
- **Python (`services/svc-feeding-vision`, `services/svc-ai-rag`):**
  - Chạy lint/syntax check và `pytest` (nếu có môi trường/test).
- **Frontend (`web/`):**
  - Chạy `npm run typecheck`, `npm run lint`, `npm run build` trong thư mục `web/`.
- **Contract & Migration Verification:**
  - So khớp trực tiếp các endpoint, HTTP method, status code, request/response schema, error body và event payload trong code mới với `contracts/openapi.yaml` và `contracts/asyncapi.yaml`.
  - Rà soát SQL migration mới (nếu có): kiểm tra `UNIQUE`, `CHECK`, `NOT NULL`, `FOREIGN KEY`, index, kiểu dữ liệu, schema isolation và tính tương thích với Entity/JPA.

#### Tầng 4B — Kiểm Thử Tự Động Nghiệp Vụ, API & OWASP Security
- **Nạp rule:** `.agents/rules/api_rules.md` và tham chiếu `.agents/skills/generate-api-tests-from-swagger/SKILL.md`.
- Thực thi thực tế các test cases đã thiết kế ở Phase 2 cho chức năng mới tạo theo phương án khả thi cao nhất:
  1. **Unit / Slice / MockMvc / TestClient Harness (Ưu tiên chạy ngay không phụ thuộc hạ tầng ngoài):**
     - Với Spring Boot / Java: viết và chạy bộ JUnit 5 / Mockito / MockMvc kiểm thử trực tiếp **Domain logic, Parser/Validator, Service business rules, DatabaseConstraintTranslator, Controller HTTP status/JSON schema, ExceptionHandler, Security/JWT/RBAC/BOLA, và OutboxPublisher/Relay** trên chính bộ test data ở Phase 3.
     - Với FastAPI / Python: viết và chạy bộ `pytest` + `TestClient`.
     - Với TypeScript/Web logic: chạy test kiểm chứng logic/parser/client.
     - *(Lưu ý repo OOSD: nếu không có `--save-tests`, đặt test harness tạm trong quá trình chạy rồi dọn sạch ở Phase 5 sau khi ghi nhận đầy đủ log & kết quả; nếu có `--save-tests` hoặc ở repo test, giữ nguyên file test sạch đẹp theo chuẩn POM/API Object Pattern).*
  2. **Live HTTP / API Endpoint Execution (Nếu user cung cấp `--url` hoặc service đang chạy local):**
     - Thực thi request thực tới các endpoint mới tạo, kiểm tra đủ **6 chuẩn Assertion** (HTTP Status, Response Schema, Key Business Fields, Error Response Detail, Response Time/SLA, Content-Type/Security Headers) và **9 hạng mục OWASP API Security** (BOLA/IDOR 403, Mass Assignment, Content-Type 415, Malformed JSON 400, Oversized Payload, Rate Limit, Concurrency/Race Condition 409, Stress/ReDoS input, No Sensitive Data Exposure).
     - Dọn dẹp mọi dữ liệu test tạo ra qua `POST` bằng `DELETE` ở bước teardown.

#### Tầng 4C — Kiểm Thử UI, Inspect DOM, Xác Minh Locator & E2E Flow (Khi có thay đổi UI hoặc `--url`)
- **Nếu chức năng thuần Backend (không thay đổi UI và không truyền `--url`):** Đánh dấu tầng 4C là **`N/A (Chức năng thuần Backend)`** và chuyển sang 4D.
- **Nếu có thay đổi Frontend (`web/`) hoặc có `--url`:**
  - **Nạp skills & rules:** `.agents/skills/ui-debug-agent/SKILL.md`, `.agents/skills/smart-locator-agent/SKILL.md`, `.agents/rules/locator_strategy.md`, `.agents/rules/playwright_rules.md` (hoặc `selenium_rules.md` / `appium_rules.md` nếu dự án dùng framework tương ứng).
  - Thực hiện đúng thứ tự bắt buộc khi có browser tool / Playwright MCP:
    ```text
    browser_navigate(url) → browser_resize(1920, 1080) → browser_wait_for(page_load) → browser_snapshot() → interact → browser_take_screenshot(on_fail)
    ```
  - **KHÔNG ĐOÁN LOCATOR:** Inspect DOM thực tế, tạo bảng Primary + Fallback Locator theo Master Priority Map (`getByRole` / `aria` → `data-testid` → `id`/`name` → CSS → relative XPath), verify mỗi locator match duy nhất 1 phần tử.
  - Chạy kịch bản UI Happy Path, Field Validation, Keyboard Accessibility (`Tab`/`Enter`), và chụp ảnh bằng chứng khi FAIL.
  - Nếu chưa có browser tool hoặc dev server chưa chạy được trong sandbox → ghi rõ `BLOCKED (ENV_REQUIRED)` kèm lệnh chạy local (`npm --prefix web run dev` / `npx playwright test --headed`).

#### Tầng 4D — Phân Loại Lỗi, Locator Healing & Phân Tích Flaky (`locator-healer-agent`, `flaky-test-analyzer`)
- Nếu có bất kỳ test nào **FAIL** ở 4A / 4B / 4C:
  1. Đọc log lỗi, stack trace, response body / screenshot để phân loại chính xác nguyên nhân gốc (Root Cause):
     - **Loại 1 — Real Bug trong code tính năng:** Ghi nhận ngay vào **Danh sách Bug Report** (KHÔNG sửa code test để giấu lỗi).
     - **Loại 2 — Broken Locator (UI đổi DOM):** Nạp `.agents/skills/locator-healer-agent/SKILL.md`, inspect DOM hiện tại, heal locator và chạy lại.
     - **Loại 3 — Flaky Test (timing, hard sleep, race condition, trùng test data):** Nạp `.agents/skills/flaky-test-analyzer/SKILL.md`, thay hard sleep bằng smart wait, làm độc lập test data, và chạy verify lại **ít nhất 2 lần liên tiếp PASS**.
     - **Loại 4 — Lỗi môi trường (DB/Broker/Server chưa chạy):** Ghi rõ `BLOCKED (ENV_REQUIRED)` kèm hướng dẫn khắc phục.

---

### Phase 5 — Dọn Dẹp (Cleanup) & Xuất Báo Cáo Kiểm Thử Tổng Hợp

1. **Cleanup bắt buộc** (theo `.agents/rules/testing_kit_global_rules.md`):
   - Quét và xóa mọi file tạm/debug (`*_debug.txt`, `debug_output.txt`, `*.tmp`, `page_snapshot.md`, `dom_dump.txt`, script chạy thử tạm).
   - Nếu đang ở repo OOSD và user không truyền `--save-tests`: xóa các file test harness tạm đã tạo trong Phase 4B và xác nhận bằng `git status --short` rằng code tính năng hoàn toàn nguyên vẹn, không sinh file rác.
2. **Xuất Báo Cáo Kiểm Thử Tổng Hợp (Tiếng Việt)** theo mẫu chuẩn sau (nếu bảng test cases dài, lưu thêm file báo cáo Markdown hoặc đề xuất export Excel/Google Sheets qua `.agents/skills/rbt-manual-testing/scripts/` hoặc đẩy Xray qua `/import-test-results-xray`):

```markdown
# Báo Cáo Kiểm Thử Tổng Hợp (/tester) — <Tên Chức Năng / Mã Jira>

## 1. Phạm Vi & Nhận Diện Chức Năng
- **Nhánh / Commit:** `<branch>` (`<commit-hash>`)
- **Files thay đổi:** <số lượng và danh sách nhóm file chính>
- **Các tầng đã chạy:** Requirements & Cross-Module | RBT Manual TC | Test Data | Static/Build | Contract | Unit/Service | API & OWASP Security | UI/Locator | Flaky/Healer

## 2. Tổng Hợp Kết Quả Kiểm Thử
| Tầng kiểm thử | Skill / Rule áp dụng | Tổng | PASS | FAIL | BLOCKED | N/A | Ghi chú |
|---|---|---:|---:|---:|---:|---:|---|
| 1. Phân tích yêu cầu & Contract | `requirements-analyzer` | ... | ... | ... | ... | ... | ... |
| 2. Thiết kế Manual TC (RBT) | `rbt-manual-testing` | ... | ... | ... | ... | ... | Self-Quality Gate 5/5 |
| 3. Sinh Test Data chuẩn hóa | `test-data-generator` | ... | ... | ... | ... | ... | Unique & traceable |
| 4. Static / Build / Checkstyle / Lint | `qa-automation-engineer` | ... | ... | ... | ... | ... | ... |
| 5. Unit / Service / Domain Tests | `qa-automation-engineer` | ... | ... | ... | ... | ... | ... |
| 6. API & OWASP Security Tests | `api_rules.md` | ... | ... | ... | ... | ... | ... |
| 7. UI / DOM / Locator / E2E | `ui-debug-agent`, `smart-locator-agent` | ... | ... | ... | ... | ... | ... |
| 8. Flaky / Locator Healing | `flaky-test-analyzer`, `locator-healer-agent` | ... | ... | ... | ... | ... | ... |

## 3. Lỗi & Rủi Ro Phát Hiện Được (Bugs / Contract Gaps / Ambiguities)
- Liệt kê từng Bug theo Severity (`Critical` / `High` / `Medium` / `Low`), kèm: `TC ID`, bước tái hiện, `Expected` vs `Actual`, `file:line` nghi vấn và đề xuất sửa.

## 4. Bộ Test Cases RBT & Test Data Chính
- Bảng Manual Test Cases chuẩn đầy đủ metadata (`TC ID | Module | Risk Level | Test Scenario | ... | Tags`) + tóm tắt bộ Test Data đã dùng.

## 5. Cleanup Summary & Kết Luận (Definition of Done)
- Danh sách file tạm đã dọn dẹp & trạng thái `git status`.
- **Kết luận:** `ĐẠT (GO)` / `CHƯA ĐẠT (NO-GO — cần sửa N lỗi Critical/High)` / `ĐẠT MỘT PHẦN (cần chạy bổ sung các ca BLOCKED trên môi trường live)`.
```

---

## Tham Chiếu Nhanh Toàn Bộ Bộ Skill Đã Tích Hợp

- **Rules:** `.agents/rules/testing_kit_rules.md`, `testing_kit_global_rules.md`, `api_rules.md`, `automation_rules.md`, `locator_strategy.md`, `playwright_rules.md`, `selenium_rules.md`, `appium_rules.md`
- **Core Skills:** `qa-automation-engineer`, `rbt-manual-testing`, `requirements-analyzer`, `ui-debug-agent`, `smart-locator-agent`, `locator-healer-agent`, `test-data-generator`, `flaky-test-analyzer`, `framework-architect`, `jira-integration`
- **Workflow Slash Commands Riêng Lẻ (khi cần chạy độc lập từng công đoạn):** `/analyze-requirement-document`, `/generate-requirements-from-website`, `/generate-testcases-from-requirements`, `/generate-manual-testcases-rbt`, `/generate-test-data`, `/generate-cross-module-test-plan`, `/generate-combinatorial-test-data`, `/generate-api-tests-from-swagger`, `/generate-application-test-plan`, `/generate-automation-framework`, `/generate-automation-from-testcases`, `/generate-automation-from-ui-flow`, `/generate-locator`, `/analyze-flaky-tests`, `/fetch-jira-requirements`, `/import-test-results-xray`
