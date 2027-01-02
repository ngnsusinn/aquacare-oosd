// Lọc nhiễu. Không phụ thuộc phần cứng, chạy được trên máy tính.
#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "aq_types.h"

// Kết quả rút gọn một loạt mẫu ADC.
typedef struct {
  float mean;    // trung bình nửa giữa (bỏ 25% thấp nhất và 25% cao nhất)
  float spread;  // max - min của nửa giữa, lớn khi tín hiệu chập chờn
} aq_burst_t;

// Sắp xếp lại `samples` tại chỗ. Trả false nếu n < 4.
bool aq_burst_reduce(uint16_t *samples, size_t n, aq_burst_t *out);

// Làm mượt giá trị giữa các chu kỳ đo.
// Lỗi được báo ngay. Sau khi hết lỗi phải có AQ_RECOVER_CYCLES chu kỳ tốt liên tiếp mới trả số,
// để dây chập chờn không lọt ra từng số lẻ.
#define AQ_RECOVER_CYCLES 3
#define AQ_EMA_ALPHA 0.3f

typedef struct {
  float ema;
  bool primed;
  uint8_t good_cycles;
  aq_fault_t held_fault;
} aq_smoother_t;

void aq_smoother_reset(aq_smoother_t *s);
aq_reading_t aq_smoother_update(aq_smoother_t *s, aq_reading_t in);

// Kiểm tra điện áp đã đứng yên chưa trước khi lấy điểm hiệu chuẩn.
#define AQ_STABLE_WINDOW 10

typedef struct {
  float v[AQ_STABLE_WINDOW];
  uint8_t count;
  uint8_t next;
} aq_stability_t;

void aq_stability_reset(aq_stability_t *s);
void aq_stability_push(aq_stability_t *s, float volts);
// Trả true và trung bình cửa sổ khi đủ mẫu và dao động không quá `max_range`.
bool aq_stability_mean(const aq_stability_t *s, float max_range, float *mean);
