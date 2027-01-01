// Hệ số hiệu chuẩn và phép tính hiệu chuẩn. Không phụ thuộc phần cứng.
#pragma once

#include <stdbool.h>
#include <stdint.h>

// Dữ liệu được lưu vào Flash. Đổi cấu trúc này thì phải đổi AQ_STORE_MAGIC trong aq_store.c.
typedef struct {
  uint32_t ph_valid;
  float ph_v7;       // điện áp ngõ ra module tại pH 7 (V)
  float ph_slope25;  // độ dốc ở 25 °C (V trên một đơn vị pH), có dấu
  float tds_k;       // hệ số đầu dò TDS, mặc định 1
  uint32_t tank_valid;
  float tank_empty_mm;  // khoảng cách cảm biến tới đáy bể, ứng với 0%
  float tank_full_mm;   // khoảng cách cảm biến tới vạch đầy, ứng với 100%
} aq_calib_t;

void aq_calib_defaults(aq_calib_t *c);

// Một điểm hiệu chuẩn pH.
typedef struct {
  float ph;      // giá trị của dung dịch chuẩn
  float volts;   // điện áp ngõ ra module pH
  float temp_c;  // nhiệt độ dung dịch lúc lấy điểm
} aq_ph_point_t;

typedef enum {
  AQ_CAL_OK = 0,
  AQ_CAL_BAD_INPUT,   // giá trị nhập ngoài dải cho phép
  AQ_CAL_TOO_CLOSE,   // hai dung dịch cách nhau dưới AQ_PH_MIN_SPAN
  AQ_CAL_BAD_SLOPE,   // độ dốc không giống một đầu dò pH còn tốt
  AQ_CAL_BAD_OFFSET   // điện áp tại pH 7 lệch quá xa giữa dải
} aq_cal_result_t;

#define AQ_PH_MIN_SPAN 2.0f

// Hệ số nhiệt của điện cực pH theo Nernst, bằng 1 ở 25 °C.
float aq_nernst_factor(float temp_c);

// Hiệu chuẩn pH 2 điểm. Chỉ ghi vào `c` khi kết quả là AQ_CAL_OK.
aq_cal_result_t aq_cal_ph(aq_calib_t *c, const aq_ph_point_t *a, const aq_ph_point_t *b);
// Hiệu chuẩn hệ số K của TDS với một dung dịch chuẩn.
aq_cal_result_t aq_cal_tds(aq_calib_t *c, float known_ppm, float volts, float temp_c);
// Khai báo hình học bể để đổi khoảng cách ra phần trăm.
aq_cal_result_t aq_cal_tank(aq_calib_t *c, float empty_mm, float full_mm);
