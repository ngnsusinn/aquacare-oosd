#include "relay_scheduler.h"

#include <Preferences.h>
#include <algorithm>
#include <time.h>

namespace aquacare {

namespace {

struct WeekInterval {
  uint32_t start;
  uint32_t end;
};

const char* nvsKeyForRelay(uint8_t relayIndex) {
  return relayIndex == RelayScheduler::kRelayPump ? "pump_sched" : "aerator_sched";
}

bool parseStartTime(const char* raw, uint16_t& outMinuteOfDay) {
  if (!raw || strlen(raw) != 5 || raw[2] != ':') {
    return false;
  }
  for (int i : {0, 1, 3, 4}) {
    if (raw[i] < '0' || raw[i] > '9') {
      return false;
    }
  }
  int hh = (raw[0] - '0') * 10 + (raw[1] - '0');
  int mm = (raw[3] - '0') * 10 + (raw[4] - '0');
  if (hh < 0 || hh > 23 || mm < 0 || mm > 59) {
    return false;
  }
  outMinuteOfDay = static_cast<uint16_t>(hh * 60 + mm);
  return true;
}

}  // namespace

const char* RelayScheduler::relayName(uint8_t relayIndex) {
  return relayIndex == kRelayPump ? "PUMP" : "AERATOR";
}

bool RelayScheduler::parseRelayIndex(const char* name, uint8_t& outIndex) {
  if (!name) return false;
  if (strcmp(name, "PUMP") == 0) {
    outIndex = kRelayPump;
    return true;
  }
  if (strcmp(name, "AERATOR") == 0) {
    outIndex = kRelayAerator;
    return true;
  }
  return false;
}

bool RelayScheduler::begin() {
  Preferences prefs;
  if (!prefs.begin(kNvsNamespace, false)) {
    return false;
  }
  prefs.end();
  loadFromNvs();
  return true;
}

void RelayScheduler::loadFromNvs() {
  for (uint8_t i = 0; i < kRelayCount; ++i) {
    counts_[i] = 0;
    activeWindowKey_[i] = 0;
    overriddenWindowKey_[i] = 0;
    loadRelayFromNvs(i);
  }
  clockErrorLogged_ = false;
}

void RelayScheduler::clearAll() {
  for (uint8_t i = 0; i < kRelayCount; ++i) {
    counts_[i] = 0;
    activeWindowKey_[i] = 0;
    overriddenWindowKey_[i] = 0;
  }
  Preferences prefs;
  if (prefs.begin(kNvsNamespace, false)) {
    prefs.clear();
    prefs.end();
  }
}

size_t RelayScheduler::scheduleCount(uint8_t relayIndex) const {
  return relayIndex < kRelayCount ? counts_[relayIndex] : 0;
}

bool RelayScheduler::hasAnySchedule() const {
  return counts_[kRelayPump] > 0 || counts_[kRelayAerator] > 0;
}

bool RelayScheduler::parseAndValidate(
    JsonArrayConst schedulesArr,
    RelayScheduleItem* outItems,
    size_t& outCount,
    String& errorDetail) const {
  if (schedulesArr.size() > kMaxRelaySchedules) {
    errorDetail = "too many schedules (max 16)";
    return false;
  }

  // Tối đa 16 lịch * 7 ngày * 2 đoạn (khi vắt qua Chủ nhật -> Thứ Hai) = 224 khoảng
  WeekInterval intervals[kMaxRelaySchedules * 7 * 2];
  size_t intervalCount = 0;
  size_t idx = 0;

  for (JsonVariantConst v : schedulesArr) {
    if (!v.is<JsonObjectConst>()) {
      errorDetail = "schedule item must be object";
      return false;
    }
    JsonObjectConst obj = v.as<JsonObjectConst>();
    const char* startStr = obj["startTime"] | "";
    uint16_t startMin = 0;
    if (!parseStartTime(startStr, startMin)) {
      errorDetail = "invalid startTime";
      return false;
    }
    if (!obj["durationSeconds"].is<long>()) {
      errorDetail = "invalid durationSeconds";
      return false;
    }
    long dur = obj["durationSeconds"].as<long>();
    if (dur < 1L || dur > static_cast<long>(kDaySeconds)) {
      errorDetail = "durationSeconds out of range 1..86400";
      return false;
    }
    if (!obj["daysOfWeek"].is<JsonArrayConst>()) {
      errorDetail = "missing daysOfWeek array";
      return false;
    }
    JsonArrayConst daysArr = obj["daysOfWeek"].as<JsonArrayConst>();
    if (daysArr.size() == 0) {
      errorDetail = "daysOfWeek empty";
      return false;
    }
    uint8_t daysMask = 0;
    for (JsonVariantConst dv : daysArr) {
      if (!dv.is<int>()) {
        errorDetail = "daysOfWeek must contain integers 1..7";
        return false;
      }
      int day = dv.as<int>();
      if (day < 1 || day > 7) {
        errorDetail = "daysOfWeek value out of range 1..7";
        return false;
      }
      uint8_t bit = static_cast<uint8_t>(1U << (day - 1));
      if (daysMask & bit) {
        errorDetail = "duplicate day in daysOfWeek";
        return false;
      }
      daysMask |= bit;

      uint32_t startSec =
          static_cast<uint32_t>(day - 1) * kDaySeconds + static_cast<uint32_t>(startMin) * 60UL;
      uint32_t endSec = startSec + static_cast<uint32_t>(dur);
      if (endSec <= kWeekSeconds) {
        intervals[intervalCount++] = {startSec, endSec};
      } else {
        intervals[intervalCount++] = {startSec, kWeekSeconds};
        intervals[intervalCount++] = {0, endSec - kWeekSeconds};
      }
    }

    outItems[idx].startMinuteOfDay = startMin;
    outItems[idx].durationSeconds = static_cast<uint32_t>(dur);
    outItems[idx].daysMask = daysMask;
    idx++;
  }

  std::sort(intervals, intervals + intervalCount, [](const WeekInterval& a, const WeekInterval& b) {
    return (a.start != b.start) ? (a.start < b.start) : (a.end < b.end);
  });
  for (size_t i = 1; i < intervalCount; ++i) {
    if (intervals[i].start < intervals[i - 1].end) {
      errorDetail = "overlapping relay schedules";
      return false;
    }
  }

  outCount = idx;
  return true;
}

bool RelayScheduler::saveRelayToNvs(uint8_t relayIndex, const String& jsonPayload) {
  Preferences prefs;
  if (!prefs.begin(kNvsNamespace, false)) {
    return false;
  }
  const char* key = nvsKeyForRelay(relayIndex);
  size_t written = prefs.putString(key, jsonPayload);
  if (written != jsonPayload.length()) {
    prefs.remove(key);
    written = prefs.putString(key, jsonPayload);
  }
  prefs.end();
  return written == jsonPayload.length();
}

void RelayScheduler::loadRelayFromNvs(uint8_t relayIndex) {
  Preferences prefs;
  if (!prefs.begin(kNvsNamespace, true)) {
    return;
  }
  String raw = prefs.getString(nvsKeyForRelay(relayIndex), "[]");
  prefs.end();

  JsonDocument doc;
  if (deserializeJson(doc, raw) != DeserializationError::Ok || !doc.is<JsonArray>()) {
    counts_[relayIndex] = 0;
    return;
  }
  RelayScheduleItem parsed[kMaxRelaySchedules];
  size_t count = 0;
  String err;
  if (parseAndValidate(doc.as<JsonArrayConst>(), parsed, count, err)) {
    for (size_t i = 0; i < count; ++i) {
      items_[relayIndex][i] = parsed[i];
    }
    counts_[relayIndex] = count;
    Serial.printf("[SCHED] Loaded %u schedule(s) for %s from NVS Flash\n",
                  static_cast<unsigned>(count),
                  relayName(relayIndex));
  } else {
    counts_[relayIndex] = 0;
    Serial.printf("[SCHED] Ignored invalid NVS schedule for %s: %s\n",
                  relayName(relayIndex),
                  err.c_str());
  }
}

bool RelayScheduler::applySetScheduleJson(
    uint8_t relayIndex,
    JsonArrayConst schedulesArr,
    int64_t nowUtcEpoch,
    bool clockValid,
    uint8_t& relayBitmap,
    const RelayApplyCallback& onApply,
    String& errorDetail) {
  if (relayIndex >= kRelayCount) {
    errorDetail = "invalid relay";
    return false;
  }
  RelayScheduleItem parsed[kMaxRelaySchedules];
  size_t count = 0;
  if (!parseAndValidate(schedulesArr, parsed, count, errorDetail)) {
    return false;
  }

  String serialized;
  serializeJson(schedulesArr, serialized);
  if (!saveRelayToNvs(relayIndex, serialized)) {
    errorDetail = "failed to persist schedules to NVS Flash";
    return false;
  }

  for (size_t i = 0; i < count; ++i) {
    items_[relayIndex][i] = parsed[i];
  }
  counts_[relayIndex] = count;
  overriddenWindowKey_[relayIndex] = 0;

  Serial.printf("[SCHED] Saved %u schedule(s) for %s to NVS Flash\n",
                static_cast<unsigned>(count),
                relayName(relayIndex));

  if (count == 0 && activeWindowKey_[relayIndex] != 0) {
    activeWindowKey_[relayIndex] = 0;
    uint8_t mask = static_cast<uint8_t>(1U << relayIndex);
    if (relayBitmap & mask) {
      relayBitmap &= static_cast<uint8_t>(~mask);
      if (onApply) onApply(relayIndex, false);
    }
  } else if (clockValid) {
    evaluateOne(relayIndex, nowUtcEpoch, relayBitmap, onApply);
  }
  return true;
}

void RelayScheduler::notifyManualRelay(
    uint8_t relayIndex, bool on, int64_t nowUtcEpoch, bool clockValid) {
  if (relayIndex >= kRelayCount) return;
  if (!clockValid) {
    activeWindowKey_[relayIndex] = 0;
    overriddenWindowKey_[relayIndex] = 0;
    return;
  }
  int64_t winKey = activeWindowStartUtc(relayIndex, nowUtcEpoch);
  if (winKey != 0) {
    activeWindowKey_[relayIndex] = winKey;
    overriddenWindowKey_[relayIndex] = on ? 0 : winKey;
  } else {
    activeWindowKey_[relayIndex] = 0;
    overriddenWindowKey_[relayIndex] = 0;
  }
}

int64_t RelayScheduler::activeWindowStartUtc(uint8_t relayIndex, int64_t nowUtcEpoch) const {
  if (relayIndex >= kRelayCount || counts_[relayIndex] == 0) {
    return 0;
  }
  time_t vnSec = static_cast<time_t>(nowUtcEpoch + kVietnamUtcOffsetSec);
  struct tm tmVn;
  gmtime_r(&vnSec, &tmVn);
  // tm_wday: 0=CN..6=T7 -> chuyển sang ISO 1=T2..7=CN
  int dayIso = (tmVn.tm_wday == 0) ? 7 : tmVn.tm_wday;
  int32_t secOfWeek =
      static_cast<int32_t>(dayIso - 1) * static_cast<int32_t>(kDaySeconds) +
      tmVn.tm_hour * 3600 +
      tmVn.tm_min * 60 +
      tmVn.tm_sec;

  for (size_t i = 0; i < counts_[relayIndex]; ++i) {
    const RelayScheduleItem& item = items_[relayIndex][i];
    int32_t startOfDay = static_cast<int32_t>(item.startMinuteOfDay) * 60;
    for (int day = 1; day <= 7; ++day) {
      if ((item.daysMask & static_cast<uint8_t>(1U << (day - 1))) == 0) {
        continue;
      }
      int32_t wStart = (day - 1) * static_cast<int32_t>(kDaySeconds) + startOfDay;
      int32_t delta = secOfWeek - wStart;
      if (delta < 0) {
        delta += static_cast<int32_t>(kWeekSeconds);
      }
      if (static_cast<uint32_t>(delta) < item.durationSeconds) {
        return nowUtcEpoch - static_cast<int64_t>(delta);
      }
    }
  }
  return 0;
}

bool RelayScheduler::evaluate(
    int64_t nowUtcEpoch,
    bool clockValid,
    uint8_t& relayBitmap,
    const RelayApplyCallback& onApply) {
  if (!clockValid) {
    if (hasAnySchedule() && !clockErrorLogged_) {
      Serial.printf(
          "[SCHED] ERROR: Đồng hồ nội chưa đồng bộ/mất giờ — không chạy lịch rơ-le, giữ nguyên"
          " trạng thái cuối (relayBitmap=0x%02X)\n",
          relayBitmap);
      clockErrorLogged_ = true;
    }
    return false;
  }
  clockErrorLogged_ = false;

  bool changed = false;
  for (uint8_t i = 0; i < kRelayCount; ++i) {
    if (evaluateOne(i, nowUtcEpoch, relayBitmap, onApply)) {
      changed = true;
    }
  }
  return changed;
}

bool RelayScheduler::evaluateOne(
    uint8_t relayIndex,
    int64_t nowUtcEpoch,
    uint8_t& relayBitmap,
    const RelayApplyCallback& onApply) {
  int64_t winKey = activeWindowStartUtc(relayIndex, nowUtcEpoch);
  int64_t prevKey = activeWindowKey_[relayIndex];
  uint8_t bit = static_cast<uint8_t>(1U << relayIndex);

  if (winKey != 0) {
    if (overriddenWindowKey_[relayIndex] == winKey) {
      return false;
    }
    if (prevKey != winKey) {
      activeWindowKey_[relayIndex] = winKey;
      overriddenWindowKey_[relayIndex] = 0;
      if ((relayBitmap & bit) == 0) {
        relayBitmap |= bit;
        Serial.printf("[SCHED] ON %s theo lịch (window=%lld, bitmap=0x%02X)\n",
                      relayName(relayIndex),
                      static_cast<long long>(winKey),
                      relayBitmap);
        if (onApply) onApply(relayIndex, true);
        return true;
      }
    }
    return false;
  }

  if (prevKey != 0) {
    bool wasOverridden = (overriddenWindowKey_[relayIndex] == prevKey);
    activeWindowKey_[relayIndex] = 0;
    overriddenWindowKey_[relayIndex] = 0;
    if (!wasOverridden && (relayBitmap & bit) != 0) {
      relayBitmap &= static_cast<uint8_t>(~bit);
      Serial.printf("[SCHED] OFF %s khi kết thúc lịch (window=%lld, bitmap=0x%02X)\n",
                    relayName(relayIndex),
                    static_cast<long long>(prevKey),
                    relayBitmap);
      if (onApply) onApply(relayIndex, false);
      return true;
    }
  }
  return false;
}

}  // namespace aquacare
