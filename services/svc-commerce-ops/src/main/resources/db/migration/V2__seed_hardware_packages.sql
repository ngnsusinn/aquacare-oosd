-- V2__seed_hardware_packages.sql
-- Task: OOP-88 [S4-11] | Service: svc-commerce-ops | Schema: commerce_ops_schema
-- Seeds initial AquaCare hardware packages matching SRS FR-COM-001 pond models.

INSERT INTO commerce_ops_schema.hardware_packages (
    id,
    package_code,
    name,
    description,
    specs,
    warranty_months,
    unit_price,
    stock_qty,
    is_active
) VALUES
    (
        '10000000-0000-4000-8000-000000000001'::uuid,
        'AQ-NURSERY-BASIC',
        'Gói Cơ Bản Bể Ươm Giống (pH + Nhiệt độ)',
        'Bộ giám sát gọn nhẹ chuyên dụng cho bể ươm giống: bo điều khiển Dual-MCU STM32 + ESP32, đầu dò pH, cảm biến nhiệt độ chống nước và 2 ngõ rơ-le điều khiển bơm/sục khí.',
        '["Bo điều khiển trung tâm Dual-MCU (STM32F411 + ESP32-S3)","Đầu dò pH công nghiệp có bù nhiệt","Cảm biến nhiệt độ nước DS18B20 chống thấm IP68","2 ngõ rơ-le điều khiển bơm & sục khí, lưu đệm ngoại tuyến 72 giờ","Hỗ trợ tắt kênh không dùng trực tiếp trên web"]'::jsonb,
        12,
        3490000.00,
        15,
        TRUE
    ),
    (
        '10000000-0000-4000-8000-000000000002'::uuid,
        'AQ-COMMERCIAL-PRO',
        'Gói Toàn Diện Ao Thương Phẩm (4 Cảm biến + Camera AI)',
        'Giải pháp đầy đủ cho ao nuôi thương phẩm: giám sát liên tục 4 chỉ số (pH, TDS, Nhiệt độ, Mực nước), Camera IP ngoài trời tích hợp thị giác máy tính và bộ điều khiển máy cho ăn thích ứng.',
        '["Bo điều khiển trung tâm Dual-MCU (STM32F411 + ESP32-S3) vỏ tủ IP65","Đủ 4 đầu dò: pH, TDS, Nhiệt độ và Mực nước siêu âm","Camera IP ngoài trời 1080p hỗ trợ RTSP quan sát mặt ao","3 ngõ rơ-le công suất cho Bơm, Sục khí và Máy cho ăn có khóa an toàn","Hỗ trợ lắp đặt tận trại và hiệu chuẩn đầu dò ban đầu"]'::jsonb,
        24,
        8950000.00,
        10,
        TRUE
    ),
    (
        '10000000-0000-4000-8000-000000000003'::uuid,
        'AQ-RAS-COMPLETE',
        'Gói Hệ Thống Tuần Hoàn RAS (4 Cảm biến + 3 Rơ-le)',
        'Tối ưu cho bể nuôi tuần hoàn trong nhà mật độ cao: theo dõi 4 thông số chất lượng nước 24/7, cảnh báo tức thời và hẹn giờ bơm/sục khí chạy độc lập ngay cả khi mất mạng.',
        '["Bo điều khiển trung tâm Dual-MCU (STM32F411 + ESP32-S3)","Bộ 4 cảm biến: pH, TDS, Nhiệt độ, Mực nước","3 kênh rơ-le độc lập hỗ trợ lịch hẹn giờ ngoại tuyến trên bo","Bộ đệm Flash lưu lịch sử tối thiểu 72 giờ khi rớt WiFi","Cảnh báo đa kênh Web Push và Email"]'::jsonb,
        18,
        6450000.00,
        8,
        TRUE
    ),
    (
        '10000000-0000-4000-8000-000000000004'::uuid,
        'AQ-KOI-COMPACT',
        'Gói Gọn Bể Cá Cảnh Koi (pH + Nhiệt độ + Mực nước)',
        'Thiết kế nhỏ gọn, thẩm mỹ cho hồ cá Koi và bể cá cảnh gia đình: theo dõi pH, nhiệt độ, chống cạn/tràn mực nước và điều khiển bơm lọc từ xa trên điện thoại.',
        '["Bo điều khiển Dual-MCU nhỏ gọn gắn tường","3 cảm biến: pH, Nhiệt độ và Mực nước","2 ngõ rơ-le cho bơm lọc và máy thổi oxy","Giao diện lưới thẻ tùy biến gọn gàng trên điện thoại","Tặng kèm dung dịch chuẩn pH 4.01 & 6.86"]'::jsonb,
        12,
        4250000.00,
        5,
        TRUE
    )
ON CONFLICT (package_code) DO NOTHING;
