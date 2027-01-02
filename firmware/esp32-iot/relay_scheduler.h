#pragma once

#include <Arduino.h>
#include <ArduinoJson.h>
#include <functional>

namespace aquacare {

// Tối đa 16 khung lịch cho mỗi rơ-le (PUMP, AERATOR), lưu bền vững trong NVS Flash (V-44, OOP-87).
constexpr size_t kMaxRelaySchedules = 16;
constexpr uint32_t kDaySeconds = 86400UL;
constexpr uint32_t kWeekSeconds = 7UL * kDaySeconds;
constexpr int32_t kVietnamUtcOffsetSec = 7L * 3600L;

struct RelayScheduleItem {
  uint16_t startMinuteOfDay = 0;  // 0..1439 (HH*60 + mm theo giờ Việt Nam UTC+07:00)
  uint32_t durationSeconds = 0;   // 1..86400
  uint8_t daysMask = 0;           // bit0 = Thứ Hai (1) .. bit6 = Chủ nhật (7)
};

class RelayScheduler {
 public:
  using RelayApplyCallback = std::function<void(uint8_t relayIndex, bool on)>;

  static constexpr uint8_t kRelayPump = 0;
  static constexpr uint8_t kRelayAerator = 1;
  static constexpr uint8_t kRelayCount = 2;

  bool begin();
  void loadFromNvs();
  void clearAll();

  // Phân tích, kiểm tra không chồng nhau (V-44), lưu NVS Flash và áp dụng ngay nếu đồng hồ hợp lệ.
  bool applySetScheduleJson(
      uint8_t relayIndex,
      JsonArrayConst schedulesArr,
      int64_t nowUtcEpoch,
      bool clockValid,
      uint8_t& relayBitmap,
      const RelayApplyCallback& onApply,
      String& errorDetail);

  // Ghi nhận lệnh tay RELAY để không ghi đè lại trong phần còn lại của khung lịch đang chạy.
  void notifyManualRelay(uint8_t relayIndex, bool on, int64_t nowUtcEpoch, bool clockValid);

  // Đánh giá lịch bơm & sục khí theo giờ Việt Nam (UTC+07:00), chạy được cả khi mất WiFi.
  // Nếu clockValid == false (mất giờ): không chạy lịch, giữ trạng thái rơ-le cuối và ghi lỗi.
  bool evaluate(
      int64_t nowUtcEpoch,
      bool clockValid,
      uint8_t& relayBitmap,
      const RelayApplyCallback& onApply);

  size_t scheduleCount(uint8_t relayIndex) const;
  bool hasAnySchedule() const;

  static const char* relayName(uint8_t relayIndex);
  static bool parseRelayIndex(const char* name, uint8_t& outIndex);

 private:
  static constexpr const char* kNvsNamespace = "aquacare-sched";

  RelayScheduleItem items_[kRelayCount][kMaxRelaySchedules];
  size_t counts_[kRelayCount] = {0, 0};
  int64_t activeWindowKey_[kRelayCount] = {0, 0};
  int64_t overriddenWindowKey_[kRelayCount] = {0, 0};
  bool clockErrorLogged_ = false;

  bool parseAndValidate(
      JsonArrayConst schedulesArr,
      RelayScheduleItem* outItems,
      size_t& outCount,
      String& errorDetail) const;
  bool saveRelayToNvs(uint8_t relayIndex, const String& jsonPayload);
  void loadRelayFromNvs(uint8_t relayIndex);
  int64_t activeWindowStartUtc(uint8_t relayIndex, int64_t nowUtcEpoch) const;
  bool evaluateOne(
      uint8_t relayIndex,
      int64_t nowUtcEpoch,
      uint8_t& relayBitmap,
      const RelayApplyCallback& onApply);
};

}  // namespace aquacare
