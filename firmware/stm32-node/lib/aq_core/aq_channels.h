// Đổi tín hiệu thô của từng kênh ra giá trị đo hoặc mã lỗi. Không phụ thuộc phần cứng.
#pragma once

#include <stdint.h>

#include "aq_calib.h"
#include "aq_types.h"

// Dải đo vật lý, khớp SRS HW-001..HW-004 và SensorChannel.java của svc-pond-config.
#define AQ_PH_MIN 0.0f
#define AQ_PH_MAX 14.0f
#define AQ_TDS_MAX_PPM 1000.0f
#define AQ_TEMP_MIN_C 0.0f
#define AQ_TEMP_MAX_C 60.0f

// Vùng đo của cảm biến siêu âm AJ-SR04M/JSN-SR04T: dưới 20 cm là vùng mù.
#define AQ_DIST_MIN_MM 200.0f
#define AQ_DIST_MAX_MM 4500.0f

// Nhiệt độ dùng để bù khi kênh nhiệt độ lỗi.
#define AQ_TEMP_FALLBACK_C 25.0f

// Tín hiệu analog sau khi rút gọn một loạt mẫu, tính tại ngõ ra module (đã nhân ngược chia áp).
typedef struct {
  float volts;
  float spread;
} aq_analog_t;

// NTC 10 kΩ B3950 kéo lên 3,3 V qua 10 kΩ. `ratio` = ADC / toàn thang. Mạch đo theo tỉ lệ nên
// không phụ thuộc điện áp 3,3 V thực tế.
aq_reading_t aq_temp_convert(float ratio, float ratio_spread);

// Chỉ kiểm tra phần điện. Hàm convert gọi sẵn, tách riêng để dùng lúc lấy điểm hiệu chuẩn.
aq_fault_t aq_ph_signal_fault(aq_analog_t in);
aq_fault_t aq_tds_signal_fault(aq_analog_t in);

aq_reading_t aq_ph_convert(aq_analog_t in, float temp_c, const aq_calib_t *c);
aq_reading_t aq_tds_convert(aq_analog_t in, float temp_c, const aq_calib_t *c);

// TDS chưa nhân hệ số K.
float aq_tds_raw_ppm(float volts, float temp_c);

typedef enum { AQ_PING_OK = 0, AQ_PING_NO_ECHO, AQ_PING_STUCK_HIGH, AQ_PING_GLITCH } aq_ping_status_t;

typedef struct {
  aq_ping_status_t status;
  uint16_t echo_us;  // độ dài xung ECHO, chỉ có nghĩa khi status == AQ_PING_OK
} aq_ping_t;

#define AQ_PING_COUNT 5

float aq_echo_to_mm(float echo_us);

// Gộp AQ_PING_COUNT lần đo thành khoảng cách (mm).
aq_reading_t aq_level_distance(const aq_ping_t pings[AQ_PING_COUNT]);
// Đổi khoảng cách thành phần trăm mực nước.
aq_reading_t aq_level_convert(aq_reading_t distance_mm, const aq_calib_t *c);
