#include <math.h>
#include <stdlib.h>
#include <string.h>

#include "app.h"
#include "uart.h"

// Điện áp phải đứng yên trong 10 chu kỳ: 10 mV tương đương khoảng 0,06 pH.
#define CAL_STABLE_V 0.010f

static const char *const HELP =
    "INFO lenh: help | show\r\n"
    "INFO   cal ph <pH dung dich>     lay lan luot 2 dung dich, vd 6.86 roi 4.00\r\n"
    "INFO   cal tds <ppm dung dich>\r\n"
    "INFO   set tank <mm toi day be> <mm toi vach day>\r\n";

static const char *cal_error(aq_cal_result_t r) {
  switch (r) {
    case AQ_CAL_OK: return "OK";
    case AQ_CAL_BAD_INPUT: return "gia tri nhap ngoai dai";
    case AQ_CAL_TOO_CLOSE: return "hai dung dich qua gan nhau";
    case AQ_CAL_BAD_SLOPE: return "do nhay dau do bat thuong, kiem tra dung dich va dau do";
    case AQ_CAL_BAD_OFFSET: return "dien ap tai pH 7 lech xa 2.5 V, chinh bien tro tren module";
  }
  return "?";
}

// Nhận số thập phân dùng dấu chấm, từ chối mọi ký tự thừa.
static bool parse_float(const char *s, float *out) {
  if (!s) return false;
  char *end;
  *out = strtof(s, &end);
  return end != s && *end == '\0' && isfinite(*out);
}

void cli_print_calib(const app_t *app) {
  const aq_calib_t *c = &app->calib;
  uart_printf("CAL rec=%lu ph=%s v7=%.4f slope25=%.4f tds_k=%.4f tank=%s empty_mm=%.0f full_mm=%.0f\r\n",
              (unsigned long)app->store.seq, c->ph_valid ? "yes" : "no", (double)c->ph_v7,
              (double)c->ph_slope25, (double)c->tds_k, c->tank_valid ? "yes" : "no",
              (double)c->tank_empty_mm, (double)c->tank_full_mm);
}

// Chỉ dùng hệ số mới khi đã nằm trong Flash, để số đang đo luôn khớp với số sau khi bật lại nguồn.
static void commit(app_t *app, const aq_calib_t *next, aq_channel_t ch) {
  if (!aq_store_save(&app->store, next)) {
    uart_printf("ERR khong ghi duoc Flash, giu he so cu\r\n");
    return;
  }
  app->calib = *next;
  aq_smoother_reset(&app->smoothers[ch]);
  uart_printf("OK da luu\r\n");
  cli_print_calib(app);
}

// Điều kiện chung trước khi lấy điểm pH hoặc TDS.
static bool take_point(const app_t *app, const aq_stability_t *st, float *volts, float *temp_c) {
  const aq_reading_t t = app->readings[AQ_CH_TEMP];
  if (t.fault != AQ_OK) {
    uart_printf("ERR kenh nhiet do dang loi (%s), chua hieu chuan duoc\r\n", aq_fault_name(t.fault));
    return false;
  }
  if (!aq_stability_mean(st, CAL_STABLE_V, volts)) {
    uart_printf("ERR tin hieu chua on dinh, cho them roi thu lai\r\n");
    return false;
  }
  *temp_c = t.value;
  return true;
}

static void cal_ph(app_t *app, float ph) {
  aq_ph_point_t p = {.ph = ph};
  if (ph < 0.0f || ph > 14.0f) {
    uart_printf("ERR %s\r\n", cal_error(AQ_CAL_BAD_INPUT));
    return;
  }
  if (!take_point(app, &app->ph_volts, &p.volts, &p.temp_c)) return;

  // Nhập lại dung dịch cũ hoặc dung dịch gần đó thì coi là lấy lại điểm thứ nhất.
  if (!app->ph_first_taken || fabsf(p.ph - app->ph_first.ph) < AQ_PH_MIN_SPAN) {
    app->ph_first = p;
    app->ph_first_taken = true;
    uart_printf("OK diem 1: pH=%.2f v=%.4f t=%.1f. Rua dau do, nhung dung dich thu hai roi cal ph\r\n",
                (double)p.ph, (double)p.volts, (double)p.temp_c);
    return;
  }

  aq_calib_t next = app->calib;
  const aq_cal_result_t r = aq_cal_ph(&next, &app->ph_first, &p);
  app->ph_first_taken = false;
  if (r != AQ_CAL_OK) {
    uart_printf("ERR %s. Giu he so cu, lam lai tu diem 1\r\n", cal_error(r));
    return;
  }
  commit(app, &next, AQ_CH_PH);
}

static void cal_tds(app_t *app, float ppm) {
  float volts, temp_c;
  if (!take_point(app, &app->tds_volts, &volts, &temp_c)) return;
  aq_calib_t next = app->calib;
  const aq_cal_result_t r = aq_cal_tds(&next, ppm, volts, temp_c);
  if (r != AQ_CAL_OK) {
    uart_printf("ERR %s\r\n", cal_error(r));
    return;
  }
  commit(app, &next, AQ_CH_TDS);
}

static void set_tank(app_t *app, float empty_mm, float full_mm) {
  aq_calib_t next = app->calib;
  if (aq_cal_tank(&next, empty_mm, full_mm) != AQ_CAL_OK) {
    uart_printf("ERR can 200 <= vach day < day be <= 4500 mm va cach nhau it nhat 50 mm\r\n");
    return;
  }
  commit(app, &next, AQ_CH_LEVEL);
}

void cli_handle(app_t *app, char *line) {
  // Khung JSON từ ESP32 (OOP-39) đi chung đường dây này, bản này chưa xử lý.
  if (line[0] == '{') return;

  char *argv[5] = {0};
  int argc = 0;
  for (char *tok = strtok(line, " \t"); tok && argc < 5; tok = strtok(NULL, " \t")) argv[argc++] = tok;
  if (argc == 0) return;

  float a, b;
  if (argc == 1 && !strcmp(argv[0], "help")) {
    uart_printf("%s", HELP);
  } else if (argc == 1 && !strcmp(argv[0], "show")) {
    cli_print_calib(app);
  } else if (argc == 3 && !strcmp(argv[0], "cal") && !strcmp(argv[1], "ph") && parse_float(argv[2], &a)) {
    cal_ph(app, a);
  } else if (argc == 3 && !strcmp(argv[0], "cal") && !strcmp(argv[1], "tds") && parse_float(argv[2], &a)) {
    cal_tds(app, a);
  } else if (argc == 4 && !strcmp(argv[0], "set") && !strcmp(argv[1], "tank") && parse_float(argv[2], &a) &&
             parse_float(argv[3], &b)) {
    set_tank(app, a, b);
  } else {
    uart_printf("ERR lenh sai, go help. So thap phan dung dau cham\r\n");
  }
}
