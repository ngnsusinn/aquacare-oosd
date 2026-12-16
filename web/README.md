# AquaCare — Web Frontend

Nền tảng IoT và Thị giác máy tính hỗ trợ giám sát, cho ăn thích ứng và quản lý thiết bị trong nuôi trồng thủy sản.

## 1. Công nghệ sử dụng

- React 18.3.1
- TypeScript 5.7.3 (strict mode)
- Vite 6
- React Router 7
- OpenAPI Generator CLI 2.44.1
- OpenAPI Generator 7.14.0 (typescript-fetch)
- CSS thuần, hỗ trợ responsive
- Kong API Gateway

## 2. Yêu cầu môi trường

- Node.js và npm tương thích với các dependencies trong package.json.
- Java để chạy OpenAPI Generator.
- Kong API Gateway để kiểm thử kết nối backend.

Môi trường phát triển đã sử dụng: Node.js 24, npm 11 và Java 24.

## 3. Cài đặt và khởi động

Thực hiện tại thư mục `web/`.

```powershell
npm ci
Copy-Item .env.example .env.local
npm run gen:api
npm run dev
```

Truy cập http://localhost:5173.

## 4. Cấu hình môi trường

File `.env.local`:

```dotenv
VITE_KONG_BASE_URL=http://localhost:8000
```

Mọi kết nối REST API và WebSocket phải sử dụng địa chỉ Kong được khai báo qua biến môi trường, không gọi trực tiếp cổng của microservices.

- REST Base Path: `/api/v1`
- WebSocket: `/ws/v1/ponds/{pondId}/live`

Nếu thiếu hoặc sai cấu hình Kong, ứng dụng hiển thị thông báo lỗi khi khởi động.

Không commit `.env.local` lên repository.

## 5. Các cổng chức năng

| Route | Cổng |
|---|---|
| /farmer | Người nuôi |
| /admin | Quản trị |
| /warehouse | Kho |
| /installation | KTV lắp đặt |
| /maintenance | KTV bảo trì |
| /support | CSKH |

Route `/` chuyển hướng về `/farmer`.

Các đường dẫn không tồn tại hiển thị trang 404.

## 6. Cấu trúc mã nguồn

```text
web/
├── src/
│   ├── api/
│   │   ├── generated/
│   │   ├── client.ts
│   │   └── gateway.ts
│   ├── components/
│   ├── config/
│   ├── layouts/
│   ├── pages/
│   ├── routes/
│   ├── styles/
│   ├── App.tsx
│   └── main.tsx
├── .env.example
├── openapitools.json
├── package.json
└── package-lock.json
```

## 7. API Client và Contract-First

Hợp đồng REST API được định nghĩa tại `contracts/openapi.yaml`.

Khi hợp đồng thay đổi, chạy:

```powershell
npm run gen:api
npm run typecheck
npm run build
```

Không sửa thủ công các file trong `src/api/generated/`.

REST API Client được khởi tạo tập trung tại `src/api/client.ts`.

Các module frontend sử dụng client tương ứng:

```typescript
import { api } from '../api/client';

const ponds = await api.pondConfig.getPonds();
```

Đường dẫn import cần điều chỉnh theo vị trí file sử dụng.

Module `src/api/gateway.ts` cung cấp các hàm xây dựng URL REST và WebSocket từ cấu hình Kong.

## 8. Kiểm tra chất lượng

```powershell
npm run typecheck
npm run build
npm run lint
npm audit
npm audit --omit=dev
```

## 9. Kết quả kiểm thử OOP-8

- Khởi động ứng dụng thành công.
- Hiển thị 6 cổng chức năng.
- TypeScript strict, typecheck và production build thành công.
- ESLint không báo lỗi.
- Responsive tại 400px, kiểm tra không cuộn ngang trên trang KTV lắp đặt.
- Menu điều hướng mobile hoạt động.
- Route không tồn tại hiển thị trang 404.
- Thiếu biến môi trường Kong hiển thị lỗi rõ ràng.
- Sinh thành công API Client từ hợp đồng OpenAPI.
- REST Client gửi request qua Kong Gateway.
- Contract-First: thay đổi kiểu PondCreate.pondName từ string sang integer, sinh lại client và xác nhận build báo lỗi TS2322. Sau khi khôi phục hợp đồng, build thành công.
- npm audit ghi nhận 0 vulnerabilities tại thời điểm kiểm thử.

Kiểm thử Gateway nhận HTTP 503 từ Kong do dịch vụ đích chưa sẵn sàng. Kết quả này xác nhận request đi qua Gateway, không phải kiểm thử thành công nghiệp vụ backend.

## 10. Phạm vi Sprint 1

OOP-8 xây dựng nền tảng frontend dùng chung cho các sprint tiếp theo.

Đăng nhập, phân quyền và nội dung nghiệp vụ chi tiết của từng cổng chưa thuộc phạm vi nhiệm vụ này.

OOP-9 sẽ tích hợp thẻ pH thời gian thực vào cổng Người nuôi.