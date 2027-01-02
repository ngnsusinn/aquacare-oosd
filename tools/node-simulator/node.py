import json
import logging
import os
import re
import time
from datetime import datetime, timedelta, timezone
from uuid import uuid4

log = logging.getLogger("node-simulator")
CHANNEL_BITS = {"PH": 1, "TDS": 2, "TEMP": 4, "LEVEL": 8}
SCHEDULABLE_RELAYS = ("PUMP", "AERATOR")
DAY_SECONDS = 86_400
WEEK_SECONDS = 7 * DAY_SECONDS
MAX_SCHEDULES_PER_RELAY = 16
VN_TZ = timezone(timedelta(hours=7))
TIME_RE = re.compile(r"^([01][0-9]|2[0-3]):([0-5][0-9])$")


def reject_constant(value):
    raise ValueError(f"Hằng số ngoài chuẩn JSON: {value}")


def validate_relay_schedules(raw):
    """Kiểm tra bảng lịch theo V-44: HH:mm, 1..86400s, ngày 1..7 duy nhất, không chồng nhau."""
    if not isinstance(raw, list) or len(raw) > MAX_SCHEDULES_PER_RELAY:
        return None
    normalized = []
    intervals = []
    for entry in raw:
        if not isinstance(entry, dict):
            return None
        start_time = entry.get("startTime")
        duration = entry.get("durationSeconds")
        days = entry.get("daysOfWeek")
        if not isinstance(start_time, str):
            return None
        m = TIME_RE.fullmatch(start_time)
        if not m:
            return None
        if type(duration) is not int or not (1 <= duration <= DAY_SECONDS):
            return None
        if not isinstance(days, list) or not days:
            return None
        seen_days = set()
        for day in days:
            if type(day) is not int or not (1 <= day <= 7) or day in seen_days:
                return None
            seen_days.add(day)
        sorted_days = sorted(seen_days)
        start_sec_of_day = int(m.group(1)) * 3600 + int(m.group(2)) * 60
        for day in sorted_days:
            start = (day - 1) * DAY_SECONDS + start_sec_of_day
            end = start + duration
            if end <= WEEK_SECONDS:
                intervals.append((start, end))
            else:
                intervals.append((start, WEEK_SECONDS))
                intervals.append((0, end - WEEK_SECONDS))
        normalized.append(
            {
                "startTime": start_time,
                "durationSeconds": duration,
                "daysOfWeek": sorted_days,
            }
        )
    intervals.sort()
    for idx in range(1, len(intervals)):
        if intervals[idx][0] < intervals[idx - 1][1]:
            return None
    return normalized


def active_window_start_utc(schedules, now_utc_epoch):
    """Trả về mốc UTC epoch bắt đầu của khung giờ đang hoạt động (giờ VN UTC+7), hoặc 0 nếu không."""
    now_sec = int(now_utc_epoch)
    local_dt = datetime.fromtimestamp(now_sec, tz=VN_TZ)
    day_1_to_7 = local_dt.isoweekday()  # 1 = Thứ Hai .. 7 = Chủ nhật
    sec_of_week = (
        (day_1_to_7 - 1) * DAY_SECONDS
        + local_dt.hour * 3600
        + local_dt.minute * 60
        + local_dt.second
    )
    for entry in schedules:
        hours, minutes = map(int, entry["startTime"].split(":"))
        start_of_day = hours * 3600 + minutes * 60
        duration = entry["durationSeconds"]
        for day in entry["daysOfWeek"]:
            w_start = (day - 1) * DAY_SECONDS + start_of_day
            delta = (sec_of_week - w_start) % WEEK_SECONDS
            if delta < duration:
                return now_sec - delta
    return 0


class Node:
    """Một luồng ghi trạng thái, bao gồm bộ đệm đo, lịch rơ-le Flash và lô đang chờ PUBACK."""

    def __init__(
        self,
        directory,
        mac,
        seq_start=None,
        *,
        max_records=4096,
        max_commands=4096,
        fw_version=None,
        stm32_fw_version=None,
    ):
        self.max_records = max_records
        self.max_commands = max_commands
        directory.mkdir(parents=True, exist_ok=True)
        self.path = directory / f"{mac}.json"
        if self.path.exists():
            self.data = json.loads(self.path.read_text(encoding="utf8"))
            self.data.setdefault("fw_version", "sim-0.2.0")
            self.data.setdefault("stm32_fw_version", "sim-stm32-0.1.0")
        else:
            legacy = directory / f"{mac}.seq"
            seq = int(legacy.read_text()) if legacy.exists() else int(time.time())
            self.data = {
                "seq": seq,
                "mask": 15,
                "relays": {"PUMP": False, "AERATOR": False},
                "fw_version": "sim-0.2.0",
                "stm32_fw_version": "sim-stm32-0.1.0",
                "schedules": {"PUMP": [], "AERATOR": []},
                "schedule_state": {
                    "PUMP": {"activeWindow": 0, "overriddenWindow": 0},
                    "AERATOR": {"activeWindow": 0, "overriddenWindow": 0},
                },
                "commands": [],
                "records": [],
                "batch": None,
            }
        if fw_version:
            self.data["fw_version"] = fw_version
        if stm32_fw_version:
            self.data["stm32_fw_version"] = stm32_fw_version
        # Tương thích ngược file trạng thái cũ chưa có trường schedules / schedule_state
        schedules = self.data.setdefault("schedules", {})
        schedule_state = self.data.setdefault("schedule_state", {})
        for relay in SCHEDULABLE_RELAYS:
            schedules.setdefault(relay, [])
            st = schedule_state.setdefault(
                relay, {"activeWindow": 0, "overriddenWindow": 0}
            )
            st.setdefault("activeWindow", 0)
            st.setdefault("overriddenWindow", 0)
        self.data.setdefault("relays", {"PUMP": False, "AERATOR": False})

        self._active_window = {
            r: int(schedule_state[r]["activeWindow"]) for r in SCHEDULABLE_RELAYS
        }
        self._overridden_window = {
            r: int(schedule_state[r]["overriddenWindow"]) for r in SCHEDULABLE_RELAYS
        }
        self._clock_error_logged = False
        if seq_start is not None:
            if self.data["records"] and seq_start < self.data["seq"]:
                raise ValueError("Không thể lùi seq khi còn số đo chờ gửi")
            self.data["seq"] = seq_start

    def relay_bitmap(self):
        return (1 if self.data["relays"].get("PUMP") else 0) | (
            2 if self.data["relays"].get("AERATOR") else 0
        )

    def save(self):
        schedule_state = self.data.setdefault("schedule_state", {})
        for relay in SCHEDULABLE_RELAYS:
            schedule_state[relay] = {
                "activeWindow": self._active_window[relay],
                "overriddenWindow": self._overridden_window[relay],
            }
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps(self.data, allow_nan=False), encoding="utf8")
        # Windows có thể tạm khóa file đích khi tiến trình khác đang đọc.
        for attempt in range(6):
            try:
                os.replace(tmp, self.path)
                return
            except PermissionError:
                if attempt == 5:
                    raise
                time.sleep(0.01 * 2**attempt)

    def command(self, raw, *, now_utc=None, clock_valid=True):
        ack, _ = self.apply_command(raw, now_utc=now_utc, clock_valid=clock_valid)
        return ack

    def apply_command(self, raw, *, now_utc=None, clock_valid=True):
        try:
            cmd = json.loads(raw, parse_constant=reject_constant)
        except (ValueError, RecursionError):
            log.warning("Lệnh không phải JSON hợp lệ")
            return None, None
        cid = cmd.get("commandId") if isinstance(cmd, dict) else None
        if not isinstance(cid, str) or not cid.strip():
            log.warning("Thiếu commandId hợp lệ")
            return None, None
        mask, relay, on = cmd.get("adcMask"), cmd.get("relay"), cmd.get("on")
        if cid in self.data["commands"]:
            return (
                {
                    "commandId": cid,
                    "status": "DUPLICATE",
                    "relayBitmap": self.relay_bitmap(),
                    "adcMask": self.data["mask"],
                },
                None,
            )
        if len(self.data["commands"]) >= self.max_commands or len(cid) > 256:
            return (
                {
                    "commandId": cid,
                    "status": "REJECTED_LOCAL",
                    "detail": "Command history full or commandId exceeds 256 characters",
                },
                None,
            )
        status = "APPLIED"
        detail = None
        ota_request = None
        eval_time = time.time() if now_utc is None else now_utc
        if cmd.get("cmd") == "SET_MASK" and type(mask) is int and 0 <= mask <= 15:
            self.data["mask"] = mask
        elif (
            cmd.get("cmd") == "RELAY"
            and relay in SCHEDULABLE_RELAYS
            and isinstance(on, bool)
        ):
            self.data["relays"][relay] = on
            if clock_valid:
                win_key = active_window_start_utc(
                    self.data["schedules"].get(relay, []), eval_time
                )
                if win_key != 0:
                    self._active_window[relay] = win_key
                    self._overridden_window[relay] = 0 if on else win_key
                else:
                    self._active_window[relay] = 0
                    self._overridden_window[relay] = 0
        elif cmd.get("cmd") == "SET_RELAY_SCHEDULE" and relay in SCHEDULABLE_RELAYS:
            validated = validate_relay_schedules(cmd.get("schedules"))
            if validated is None:
                status = "REJECTED_LOCAL"
                detail = "Invalid or overlapping relay schedules"
            else:
                self.data["schedules"][relay] = validated
                self._overridden_window[relay] = 0
                if not validated and self._active_window[relay] != 0:
                    self.data["relays"][relay] = False
                    self._active_window[relay] = 0
                elif clock_valid:
                    self._evaluate_one(relay, eval_time)
                log.info(
                    "Đã lưu %d khung lịch cho %s vào trạng thái Flash giả lập",
                    len(validated),
                    relay,
                )
        elif cmd.get("cmd") == "OTA" and self._is_valid_ota_command(cmd):
            ota_request = dict(cmd)
        else:
            status = "REJECTED_LOCAL"
        self.data["commands"].append(cid)
        self.save()
        ack = {
            "commandId": cid,
            "status": status,
            "relayBitmap": self.relay_bitmap(),
            "adcMask": self.data["mask"],
        }
        if detail:
            ack["detail"] = detail
        return ack, ota_request

    @staticmethod
    def _is_valid_ota_command(cmd):
        required_str = ("jobId", "url", "sha256", "versionTag")
        if any(
            not isinstance(cmd.get(field), str) or not cmd[field].strip()
            for field in required_str
        ):
            return False
        if cmd.get("targetMcu") not in ("ESP32", "STM32_BUNDLE"):
            return False
        size = cmd.get("sizeBytes")
        return type(size) is int and size > 0

    def update_fw_version(self, target_mcu, version_tag):
        if target_mcu == "STM32_BUNDLE":
            self.data["stm32_fw_version"] = version_tag
        else:
            self.data["fw_version"] = version_tag
        self.save()

    def evaluate_schedules(self, now_utc, *, clock_valid=True):
        """Đánh giá lịch bơm/sục khí theo giờ VN (UTC+7). Mất giờ thì giữ rơ-le cuối và ghi lỗi."""
        has_any = any(self.data["schedules"].get(r) for r in SCHEDULABLE_RELAYS)
        if not clock_valid:
            if has_any and not self._clock_error_logged:
                log.error(
                    "[SCHED] Đồng hồ nội mất giờ/chưa đồng bộ — không chạy lịch rơ-le, giữ nguyên"
                    " trạng thái cuối (relays=%s, bitmap=%d)",
                    self.data["relays"],
                    self.relay_bitmap(),
                )
                self._clock_error_logged = True
            return False
        self._clock_error_logged = False
        changed = False
        for relay in SCHEDULABLE_RELAYS:
            if self._evaluate_one(relay, now_utc):
                changed = True
        if changed:
            self.save()
        return changed

    def _evaluate_one(self, relay, now_utc):
        schedules = self.data["schedules"].get(relay, [])
        win_key = active_window_start_utc(schedules, now_utc)
        prev_key = self._active_window[relay]
        if win_key != 0:
            if self._overridden_window[relay] == win_key:
                return False
            if prev_key != win_key or not self.data["relays"].get(relay, False):
                self._active_window[relay] = win_key
                self._overridden_window[relay] = 0
                if not self.data["relays"].get(relay, False):
                    self.data["relays"][relay] = True
                    log.info(
                        "[SCHED] Bật %s theo lịch (window=%d, bitmap=%d)",
                        relay,
                        win_key,
                        self.relay_bitmap(),
                    )
                    return True
                return True
            return False
        # Đang nằm ngoài mọi khung lịch
        if prev_key != 0:
            was_overridden = self._overridden_window[relay] == prev_key
            self._active_window[relay] = 0
            self._overridden_window[relay] = 0
            if not was_overridden and self.data["relays"].get(relay, False):
                self.data["relays"][relay] = False
                log.info(
                    "[SCHED] Tắt %s khi hết khung lịch (window=%d, bitmap=%d)",
                    relay,
                    prev_key,
                    self.relay_bitmap(),
                )
                return True
        return False

    def sample(self, readings, timestamp, *, online=False):
        active = {
            k: v for k, v in readings.items() if self.data["mask"] & CHANNEL_BITS[k]
        }
        if not active:
            return None
        if len(self.data["records"]) >= self.max_records:
            log.warning("Bộ đệm đầy, tạm ngừng lấy mẫu đến khi gửi bù được")
            return None
        record = {"seq": self.data["seq"], "recordedAt": timestamp, "readings": active}
        self.data["seq"] += 1
        # Giữ topic qua restart. Mẫu cũ chưa có nhãn vẫn được gửi bù.
        self.data["records"].append({"telemetry": record} if online else record)
        self.save()
        return record

    def batch(self, size):
        if not self.data["batch"]:
            records = []
            for record in self.data["records"][:size]:
                if "telemetry" in record:
                    break
                records.append(record)
            if not records:
                raise ValueError("Không có mẫu ngoại tuyến ở đầu hàng đợi")
            self.data["batch"] = {
                "batchId": str(uuid4()),
                "records": records,
            }
            self.save()
        return self.data["batch"]

    def confirm(self):
        batch = self.data["batch"]
        del self.data["records"][: len(batch["records"]) if batch else 1]
        self.data["batch"] = None
        self.save()
