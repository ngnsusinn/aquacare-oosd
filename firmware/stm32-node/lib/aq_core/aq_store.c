#include "aq_store.h"

#include <string.h>

#define AQ_STORE_MAGIC 0x41514331u  // "AQC1"
#define RECORD_WORDS 16

typedef union {
  struct {
    uint32_t magic;
    uint32_t seq;
    aq_calib_t data;
  } f;
  uint32_t words[RECORD_WORDS];  // từ cuối là CRC32 của 15 từ trước
} record_t;

_Static_assert(sizeof(record_t) == RECORD_WORDS * 4, "record_t phải đúng 64 byte");
_Static_assert(sizeof(aq_calib_t) <= (RECORD_WORDS - 3) * 4, "aq_calib_t đè lên CRC");

static uint32_t crc32(const uint8_t *p, size_t n) {
  uint32_t crc = 0xFFFFFFFFu;
  while (n--) {
    crc ^= *p++;
    for (int i = 0; i < 8; ++i) crc = (crc >> 1) ^ (0xEDB88320u & (0u - (crc & 1u)));
  }
  return ~crc;
}

static uint32_t record_crc(const record_t *r) {
  return crc32((const uint8_t *)r->words, (RECORD_WORDS - 1) * 4);
}

static void read_record(const aq_flash_t *fl, int sector, uint32_t off, record_t *r) {
  memcpy(r, fl->base[sector] + off, sizeof(*r));
}

static bool is_valid(const record_t *r) {
  return r->f.magic == AQ_STORE_MAGIC && r->words[RECORD_WORDS - 1] == record_crc(r);
}

static bool is_blank(const record_t *r) {
  for (int i = 0; i < RECORD_WORDS; ++i) {
    if (r->words[i] != 0xFFFFFFFFu) return false;
  }
  return true;
}

// Vị trí ngay sau ô cuối cùng đã bị ghi, kể cả ô ghi dở.
static uint32_t end_of_used(const aq_flash_t *fl, int sector) {
  uint32_t off = fl->sector_size;
  record_t r;
  while (off >= sizeof(r)) {
    read_record(fl, sector, off - sizeof(r), &r);
    if (!is_blank(&r)) break;
    off -= sizeof(r);
  }
  return off;
}

bool aq_store_load(aq_store_t *s, const aq_flash_t *flash, aq_calib_t *out) {
  s->flash = flash;
  s->sector = 0;
  s->seq = 0;
  aq_calib_defaults(out);

  bool found = false;
  for (int sector = 0; sector < 2; ++sector) {
    for (uint32_t off = 0; off + sizeof(record_t) <= flash->sector_size; off += sizeof(record_t)) {
      record_t r;
      read_record(flash, sector, off, &r);
      if (!is_valid(&r) || (found && r.f.seq <= s->seq)) continue;
      found = true;
      s->seq = r.f.seq;
      s->sector = sector;
      *out = r.f.data;
    }
  }
  s->next_offset = end_of_used(flash, s->sector);
  return found;
}

bool aq_store_save(aq_store_t *s, const aq_calib_t *c) {
  const aq_flash_t *fl = s->flash;
  if (s->next_offset + sizeof(record_t) > fl->sector_size) {
    // Sector đang dùng đã đầy: xóa sector kia rồi ghi tiếp ở đó, bản mới nhất ở đây còn nguyên.
    const int other = 1 - s->sector;
    if (!fl->erase(other)) return false;
    s->sector = other;
    s->next_offset = 0;
  }

  record_t r;
  memset(&r, 0, sizeof(r));
  r.f.magic = AQ_STORE_MAGIC;
  r.f.seq = s->seq + 1;
  r.f.data = *c;
  r.words[RECORD_WORDS - 1] = record_crc(&r);

  const uint32_t off = s->next_offset;
  s->next_offset += sizeof(r);  // ô ghi hỏng cũng bỏ qua, lần sau ghi ô kế tiếp
  if (!fl->program(s->sector, off, r.words, RECORD_WORDS)) return false;

  record_t back;
  read_record(fl, s->sector, off, &back);
  if (memcmp(&back, &r, sizeof(r)) != 0) return false;
  s->seq = r.f.seq;
  return true;
}
