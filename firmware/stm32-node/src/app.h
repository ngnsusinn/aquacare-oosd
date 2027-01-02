// Trạng thái chung giữa vòng đo (main.c) và lệnh hiệu chuẩn (cli.c).
#pragma once

#include <stdbool.h>

#include "aq_calib.h"
#include "aq_filter.h"
#include "aq_store.h"
#include "aq_types.h"

typedef struct {
  aq_calib_t calib;
  aq_store_t store;
  aq_reading_t readings[AQ_CH_COUNT];  // kết quả chu kỳ gần nhất, đã lọc
  aq_smoother_t smoothers[AQ_CH_COUNT];
  aq_stability_t ph_volts;   // điện áp module pH các chu kỳ gần đây
  aq_stability_t tds_volts;  // điện áp module TDS các chu kỳ gần đây
  aq_ph_point_t ph_first;    // điểm hiệu chuẩn pH thứ nhất
  bool ph_first_taken;
} app_t;

void cli_handle(app_t *app, char *line);
void cli_print_calib(const app_t *app);
