#include "aq_filter.h"

#include <stdlib.h>

static int cmp_u16(const void *a, const void *b) {
  return (int)*(const uint16_t *)a - (int)*(const uint16_t *)b;
}

bool aq_burst_reduce(uint16_t *samples, size_t n, aq_burst_t *out) {
  if (n < 4) return false;
  qsort(samples, n, sizeof(samples[0]), cmp_u16);
  const size_t lo = n / 4;
  const size_t hi = n - lo;  // không tính hi
  uint32_t sum = 0;
  for (size_t i = lo; i < hi; ++i) sum += samples[i];
  out->mean = (float)sum / (float)(hi - lo);
  out->spread = (float)(samples[hi - 1] - samples[lo]);
  return true;
}

void aq_smoother_reset(aq_smoother_t *s) {
  s->ema = 0.0f;
  s->primed = false;
  s->good_cycles = 0;
  s->held_fault = AQ_OK;
}

aq_reading_t aq_smoother_update(aq_smoother_t *s, aq_reading_t in) {
  if (in.fault != AQ_OK) {
    s->primed = false;
    s->good_cycles = 0;
    s->held_fault = in.fault;
    return in;
  }
  if (s->held_fault != AQ_OK) {
    if (++s->good_cycles < AQ_RECOVER_CYCLES) return aq_fault(s->held_fault);
    s->held_fault = AQ_OK;
  }
  if (!s->primed) {
    s->ema = in.value;
    s->primed = true;
  } else {
    s->ema += AQ_EMA_ALPHA * (in.value - s->ema);
  }
  return aq_value(s->ema);
}

void aq_stability_reset(aq_stability_t *s) {
  s->count = 0;
  s->next = 0;
}

void aq_stability_push(aq_stability_t *s, float volts) {
  s->v[s->next] = volts;
  s->next = (uint8_t)((s->next + 1) % AQ_STABLE_WINDOW);
  if (s->count < AQ_STABLE_WINDOW) s->count++;
}

bool aq_stability_mean(const aq_stability_t *s, float max_range, float *mean) {
  if (s->count < AQ_STABLE_WINDOW) return false;
  float lo = s->v[0], hi = s->v[0], sum = 0.0f;
  for (int i = 0; i < AQ_STABLE_WINDOW; ++i) {
    if (s->v[i] < lo) lo = s->v[i];
    if (s->v[i] > hi) hi = s->v[i];
    sum += s->v[i];
  }
  if (hi - lo > max_range) return false;
  *mean = sum / AQ_STABLE_WINDOW;
  return true;
}
