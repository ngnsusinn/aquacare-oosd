#include "flash_port.h"

#include "board.h"

#define SECTOR_A_ADDR 0x08040000U
#define SECTOR_B_ADDR 0x08060000U

static const uint32_t ADDR[2] = {SECTOR_A_ADDR, SECTOR_B_ADDR};
static const uint32_t SECTOR_ID[2] = {FLASH_SECTOR_6, FLASH_SECTOR_7};

// Xóa 128 KB mất tới 2 giây và CPU đứng trong lúc đó, watchdog 8 giây vẫn chịu được.
static bool port_erase(int sector) {
  FLASH_EraseInitTypeDef e = {
      .TypeErase = FLASH_TYPEERASE_SECTORS,
      .Sector = SECTOR_ID[sector],
      .NbSectors = 1,
      .VoltageRange = FLASH_VOLTAGE_RANGE_3,
  };
  uint32_t bad = 0;
  if (HAL_FLASH_Unlock() != HAL_OK) return false;
  const bool ok = HAL_FLASHEx_Erase(&e, &bad) == HAL_OK;
  HAL_FLASH_Lock();
  return ok;
}

static bool port_program(int sector, uint32_t offset, const uint32_t *words, size_t count) {
  if (HAL_FLASH_Unlock() != HAL_OK) return false;
  bool ok = true;
  for (size_t i = 0; i < count && ok; ++i) {
    ok = HAL_FLASH_Program(FLASH_TYPEPROGRAM_WORD, ADDR[sector] + offset + i * 4U, words[i]) == HAL_OK;
  }
  HAL_FLASH_Lock();
  return ok;
}

const aq_flash_t flash_port = {
    .base = {(const uint8_t *)SECTOR_A_ADDR, (const uint8_t *)SECTOR_B_ADDR},
    .sector_size = 128U * 1024U,
    .erase = port_erase,
    .program = port_program,
};
