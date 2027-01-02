#include "aq_calib.h"

#include <math.h>
#include <string.h>

#include "aq_channels.h"

// Điện cực pH lý tưởng cho 59 mV/pH ở 25 °C, module khuếch đại khoảng 3 lần nên độ dốc thường gần
// 0,18 V/pH. Dải dưới đủ rộng cho module khác hệ số, nhưng loại được đầu dò hỏng (độ dốc gần 0).
#define PH_SLOPE_MIN 0.08f
#define PH_SLOPE_MAX 0.40f
// Ở pH 7 ngõ ra phải nằm quanh giữa dải, nếu không sẽ thiếu chỗ cho hai đầu dải đo.
#define PH_V7_MIN 1.5f
#define PH_V7_MAX 3.5f

#define TDS_K_MIN 0.25f
#define TDS_K_MAX 4.0f
#define TDS_CAL_MIN_PPM 50.0f

#define TANK_MIN_SPAN_MM 50.0f

static bool in_range(float v, float lo, float hi) { return v >= lo && v <= hi; }  // NaN -> false

void aq_calib_defaults(aq_calib_t *c) {
  memset(c, 0, sizeof(*c));
  c->tds_k = 1.0f;
}

float aq_nernst_factor(float temp_c) { return (temp_c + 273.15f) / 298.15f; }

aq_cal_result_t aq_cal_ph(aq_calib_t *c, const aq_ph_point_t *a, const aq_ph_point_t *b) {
  if (!in_range(a->ph, AQ_PH_MIN, AQ_PH_MAX) || !in_range(b->ph, AQ_PH_MIN, AQ_PH_MAX)) {
    return AQ_CAL_BAD_INPUT;
  }
  if (fabsf(a->ph - b->ph) < AQ_PH_MIN_SPAN) return AQ_CAL_TOO_CLOSE;

  // V = v7 + slope25 * nernst(T) * (pH - 7)
  const float xa = aq_nernst_factor(a->temp_c) * (a->ph - 7.0f);
  const float xb = aq_nernst_factor(b->temp_c) * (b->ph - 7.0f);
  const float slope = (a->volts - b->volts) / (xa - xb);
  const float v7 = a->volts - slope * xa;
  if (!in_range(fabsf(slope), PH_SLOPE_MIN, PH_SLOPE_MAX)) return AQ_CAL_BAD_SLOPE;
  if (!in_range(v7, PH_V7_MIN, PH_V7_MAX)) return AQ_CAL_BAD_OFFSET;

  c->ph_v7 = v7;
  c->ph_slope25 = slope;
  c->ph_valid = 1;
  return AQ_CAL_OK;
}

aq_cal_result_t aq_cal_tds(aq_calib_t *c, float known_ppm, float volts, float temp_c) {
  if (!in_range(known_ppm, TDS_CAL_MIN_PPM, AQ_TDS_MAX_PPM)) return AQ_CAL_BAD_INPUT;
  const float k = known_ppm / aq_tds_raw_ppm(volts, temp_c);
  if (!in_range(k, TDS_K_MIN, TDS_K_MAX)) return AQ_CAL_BAD_SLOPE;
  c->tds_k = k;
  return AQ_CAL_OK;
}

aq_cal_result_t aq_cal_tank(aq_calib_t *c, float empty_mm, float full_mm) {
  if (!in_range(empty_mm, AQ_DIST_MIN_MM, AQ_DIST_MAX_MM) ||
      !in_range(full_mm, AQ_DIST_MIN_MM, AQ_DIST_MAX_MM) || empty_mm - full_mm < TANK_MIN_SPAN_MM) {
    return AQ_CAL_BAD_INPUT;
  }
  c->tank_empty_mm = empty_mm;
  c->tank_full_mm = full_mm;
  c->tank_valid = 1;
  return AQ_CAL_OK;
}
