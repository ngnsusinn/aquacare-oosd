// Kiểu dữ liệu dùng chung của phần lõi.
#pragma once

typedef enum { AQ_CH_PH = 0, AQ_CH_TDS, AQ_CH_TEMP, AQ_CH_LEVEL, AQ_CH_COUNT } aq_channel_t;

typedef enum {
  AQ_OK = 0,
  AQ_FAULT_PROBE_OPEN,      // hở mạch, không có tín hiệu
  AQ_FAULT_PROBE_SHORT,     // chập
  AQ_FAULT_SIGNAL_UNSTABLE, // tín hiệu nhảy giữa nhiều mức trong một lần đo
  AQ_FAULT_OUT_OF_RANGE,    // ngoài dải đo vật lý
  AQ_FAULT_NOT_CALIBRATED   // chưa hiệu chuẩn nên chưa đổi ra số được
} aq_fault_t;

// `value` chỉ có nghĩa khi fault == AQ_OK. Khi có lỗi, `value` luôn bằng 0.
typedef struct {
  float value;
  aq_fault_t fault;
} aq_reading_t;

static inline aq_reading_t aq_value(float v) {
  aq_reading_t r = {v, AQ_OK};
  return r;
}

static inline aq_reading_t aq_fault(aq_fault_t f) {
  aq_reading_t r = {0.0f, f};
  return r;
}

// Tên kênh và mã lỗi dạng chuỗi, khớp khóa `readings`/`faults` của contracts/asyncapi.yaml.
const char *aq_channel_name(aq_channel_t ch);
const char *aq_fault_name(aq_fault_t f);
