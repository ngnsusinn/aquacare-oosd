// Lưu hệ số hiệu chuẩn vào Flash theo kiểu ghi nối tiếp trên hai sector.
// Mỗi lần lưu ghi thêm một bản ghi có số thứ tự và CRC, bản cũ còn nguyên cho tới khi bản mới ghi
// xong, nên mất điện giữa chừng vẫn đọc lại được hệ số trước đó.
#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "aq_calib.h"

// Lớp truy cập Flash do phần cứng cung cấp. `offset` tính theo byte từ đầu sector.
typedef struct {
  const uint8_t *base[2];
  uint32_t sector_size;
  bool (*erase)(int sector);
  bool (*program)(int sector, uint32_t offset, const uint32_t *words, size_t count);
} aq_flash_t;

typedef struct {
  const aq_flash_t *flash;
  int sector;
  uint32_t next_offset;
  uint32_t seq;
} aq_store_t;

// Tìm bản ghi hợp lệ mới nhất. Trả false và giá trị mặc định nếu chưa có bản nào.
bool aq_store_load(aq_store_t *s, const aq_flash_t *flash, aq_calib_t *out);
// Ghi rồi đọc lại để kiểm tra.
bool aq_store_save(aq_store_t *s, const aq_calib_t *c);
