// USART1 (PA9/PA10), 115200 8N1: ghi nhật ký và nhận lệnh hiệu chuẩn.
#pragma once

#include <stdbool.h>
#include <stddef.h>

void uart_init(void);
void uart_printf(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
// Lấy một dòng hoàn chỉnh (đã bỏ CR/LF). Dòng dài quá `size` bị bỏ cả dòng.
bool uart_read_line(char *buf, size_t size);
