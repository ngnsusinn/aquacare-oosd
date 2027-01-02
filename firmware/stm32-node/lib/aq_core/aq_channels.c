#include "aq_channels.h"

#include <math.h>
#include <stdbool.h>

const char *aq_channel_name(aq_channel_t ch) {
  static const char *const names[AQ_CH_COUNT] = {"PH", "TDS", "TEMP", "LEVEL"};
  return ch < AQ_CH_COUNT ? names[ch] : "?";
}

const char *aq_fault_name(aq_fault_t f) {
  switch (f) {
    case AQ_OK: return "OK";
    case AQ_FAULT_PROBE_OPEN: return "PROBE_OPEN";
    case AQ_FAULT_PROBE_SHORT: return "PROBE_SHORT";
    case AQ_FAULT_SIGNAL_UNSTABLE: return "SIGNAL_UNSTABLE";
    case AQ_FAULT_OUT_OF_RANGE: return "OUT_OF_RANGE";
    case AQ_FAULT_NOT_CALIBRATED: return "NOT_CALIBRATED";
  }
  return "?";
}

// ---- Nhiệt độ ----

#define NTC_R25_OHM 10000.0f
#define NTC_PULLUP_OHM 10000.0f
#define NTC_BETA 3950.0f
#define KELVIN_0C 273.15f
#define KELVIN_25C 298.15f

// 0–60 °C ứng với tỉ lệ 0,77–0,20. Hai ngưỡng dưới nằm xa hẳn dải đó: trên 0,97 là NTC lớn hơn
// 320 kΩ (dưới -40 °C), dưới 0,03 là nhỏ hơn 310 Ω (trên 130 °C).
#define NTC_RATIO_OPEN 0.97f
#define NTC_RATIO_SHORT 0.03f
#define NTC_SPREAD_MAX 0.03f

aq_reading_t aq_temp_convert(float ratio, float ratio_spread) {
  if (ratio_spread > NTC_SPREAD_MAX) return aq_fault(AQ_FAULT_SIGNAL_UNSTABLE);
  if (ratio > NTC_RATIO_OPEN) return aq_fault(AQ_FAULT_PROBE_OPEN);
  if (ratio < NTC_RATIO_SHORT) return aq_fault(AQ_FAULT_PROBE_SHORT);

  const float ohm = NTC_PULLUP_OHM * ratio / (1.0f - ratio);
  const float kelvin = 1.0f / (1.0f / KELVIN_25C + logf(ohm / NTC_R25_OHM) / NTC_BETA);
  const float temp_c = kelvin - KELVIN_0C;
  if (temp_c < AQ_TEMP_MIN_C || temp_c > AQ_TEMP_MAX_C) return aq_fault(AQ_FAULT_OUT_OF_RANGE);
  return aq_value(temp_c);
}

// ---- pH ----

// Module pH ra khoảng 1–4 V trong cả dải 0–14. Rút cáp tín hiệu thì điện trở chia áp kéo chân về
// 0 V; chập lên +5 V thì vượt 4,6 V.
#define PH_OPEN_V 0.20f
#define PH_SHORT_V 4.60f
#define PH_SPREAD_MAX_V 0.20f

aq_fault_t aq_ph_signal_fault(aq_analog_t in) {
  if (in.spread > PH_SPREAD_MAX_V) return AQ_FAULT_SIGNAL_UNSTABLE;
  if (in.volts < PH_OPEN_V) return AQ_FAULT_PROBE_OPEN;
  if (in.volts > PH_SHORT_V) return AQ_FAULT_PROBE_SHORT;
  return AQ_OK;
}

aq_reading_t aq_ph_convert(aq_analog_t in, float temp_c, const aq_calib_t *c) {
  const aq_fault_t f = aq_ph_signal_fault(in);
  if (f != AQ_OK) return aq_fault(f);
  if (!c->ph_valid) return aq_fault(AQ_FAULT_NOT_CALIBRATED);

  const float ph = 7.0f + (in.volts - c->ph_v7) / (c->ph_slope25 * aq_nernst_factor(temp_c));
  if (!(ph >= AQ_PH_MIN && ph <= AQ_PH_MAX)) return aq_fault(AQ_FAULT_OUT_OF_RANGE);
  return aq_value(ph);
}

// ---- TDS ----

// Module ra 0–2,3 V. Nước bể luôn có khoáng nên điện áp gần 0 (dưới khoảng 6 ppm) được coi là
// đầu dò không nhúng nước hoặc hở dây.
#define TDS_OPEN_V 0.015f
#define TDS_SHORT_V 2.60f
#define TDS_SPREAD_MAX_V 0.20f
#define TDS_TEMP_COEFF 0.02f

aq_fault_t aq_tds_signal_fault(aq_analog_t in) {
  if (in.spread > TDS_SPREAD_MAX_V) return AQ_FAULT_SIGNAL_UNSTABLE;
  if (in.volts < TDS_OPEN_V) return AQ_FAULT_PROBE_OPEN;
  if (in.volts > TDS_SHORT_V) return AQ_FAULT_PROBE_SHORT;
  return AQ_OK;
}

// Công thức của hãng cho TDS Meter V1.0 (DFRobot SEN0244), quy điện áp về 25 °C trước.
float aq_tds_raw_ppm(float volts, float temp_c) {
  const float v = volts / (1.0f + TDS_TEMP_COEFF * (temp_c - 25.0f));
  return (133.42f * v * v * v - 255.86f * v * v + 857.39f * v) * 0.5f;
}

aq_reading_t aq_tds_convert(aq_analog_t in, float temp_c, const aq_calib_t *c) {
  const aq_fault_t f = aq_tds_signal_fault(in);
  if (f != AQ_OK) return aq_fault(f);
  const float ppm = aq_tds_raw_ppm(in.volts, temp_c) * c->tds_k;
  if (!(ppm >= 0.0f && ppm <= AQ_TDS_MAX_PPM)) return aq_fault(AQ_FAULT_OUT_OF_RANGE);
  return aq_value(ppm);
}

// ---- Mực nước ----

// Tốc độ âm thanh trong không khí 25 °C là 346 m/s, sóng đi và về nên chia đôi.
#define SOUND_MM_PER_US 0.346f
#define PING_MIN_OK 3
#define PING_AGREE_MM 30.0f

float aq_echo_to_mm(float echo_us) { return echo_us * SOUND_MM_PER_US / 2.0f; }

aq_reading_t aq_level_distance(const aq_ping_t pings[AQ_PING_COUNT]) {
  float mm[AQ_PING_COUNT];
  int ok = 0, no_echo = 0, stuck = 0;
  for (int i = 0; i < AQ_PING_COUNT; ++i) {
    switch (pings[i].status) {
      case AQ_PING_OK: {
        // Chèn có thứ tự để lấy trung vị.
        const float d = aq_echo_to_mm(pings[i].echo_us);
        int j = ok++;
        while (j > 0 && mm[j - 1] > d) {
          mm[j] = mm[j - 1];
          --j;
        }
        mm[j] = d;
        break;
      }
      case AQ_PING_NO_ECHO: no_echo++; break;
      case AQ_PING_STUCK_HIGH: stuck++; break;
      case AQ_PING_GLITCH: break;
    }
  }
  if (ok < PING_MIN_OK) {
    if (stuck >= PING_MIN_OK) return aq_fault(AQ_FAULT_PROBE_SHORT);
    if (no_echo >= PING_MIN_OK) return aq_fault(AQ_FAULT_PROBE_OPEN);
    return aq_fault(AQ_FAULT_SIGNAL_UNSTABLE);
  }

  const float median = (ok % 2) ? mm[ok / 2] : (mm[ok / 2 - 1] + mm[ok / 2]) / 2.0f;
  int agree = 0;
  for (int i = 0; i < ok; ++i) {
    if (fabsf(mm[i] - median) <= PING_AGREE_MM) agree++;
  }
  if (agree < PING_MIN_OK) return aq_fault(AQ_FAULT_SIGNAL_UNSTABLE);
  if (median < AQ_DIST_MIN_MM || median > AQ_DIST_MAX_MM) return aq_fault(AQ_FAULT_OUT_OF_RANGE);
  return aq_value(median);
}

// Nước không thể thấp hơn đáy bể: quá 5% dưới đáy thì coi là số đo sai (cảm biến lệch hướng hoặc
// khai báo bể sai). Nước cao hơn vạch đầy là chuyện có thật nên giữ ở 100%.
#define LEVEL_BELOW_EMPTY_PCT (-5.0f)

aq_reading_t aq_level_convert(aq_reading_t distance_mm, const aq_calib_t *c) {
  if (distance_mm.fault != AQ_OK) return distance_mm;
  if (!c->tank_valid) return aq_fault(AQ_FAULT_NOT_CALIBRATED);
  float pct = 100.0f * (c->tank_empty_mm - distance_mm.value) / (c->tank_empty_mm - c->tank_full_mm);
  if (!(pct >= LEVEL_BELOW_EMPTY_PCT)) return aq_fault(AQ_FAULT_OUT_OF_RANGE);
  if (pct < 0.0f) pct = 0.0f;
  if (pct > 100.0f) pct = 100.0f;
  return aq_value(pct);
}
