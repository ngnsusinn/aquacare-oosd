import type { TelemetryPoint } from '../../api/generated';
import { describe, status } from '../access/session';
import { labels } from '../dashboard/layout';
import type { Channel } from '../pond/telemetry';

export type HistoryRange = '1h' | '24h' | '7d' | '30d';

export type RangeOption = {
  id: HistoryRange;
  label: string;
  durationMs: number;
  bucketNote: string;
};

export const RANGES: readonly RangeOption[] = [
  { id: '1h', label: '1 giờ', durationMs: 60 * 60_000, bucketNote: 'Mẫu thô hoặc gộp ≥ 1 phút' },
  { id: '24h', label: '24 giờ', durationMs: 24 * 60 * 60_000, bucketNote: 'Mẫu thô hoặc gộp 5 phút' },
  { id: '7d', label: '7 ngày', durationMs: 7 * 24 * 60 * 60_000, bucketNote: 'Gộp 30 phút' },
  { id: '30d', label: '30 ngày', durationMs: 30 * 24 * 60 * 60_000, bucketNote: 'Gộp 2 giờ' },
];

export type ChannelMeta = {
  key: Channel;
  label: string;
  unit: string;
  digits: number;
  minLimit: number;
  maxLimit: number;
  flatPad: number;
  iconPath: string;
};

export const CHANNEL_META: Record<Channel, ChannelMeta> = {
  PH: {
    key: 'PH',
    label: labels.PH,
    unit: 'pH',
    digits: 2,
    minLimit: 0,
    maxLimit: 14,
    flatPad: 0.5,
    iconPath: 'M12 2C10 6 4 11 4 14a8 8 0 0 0 16 0C20 11 14 6 12 2ZM8 14q0 3 3 4',
  },
  TDS: {
    key: 'TDS',
    label: labels.TDS,
    unit: 'ppm',
    digits: 0,
    minLimit: 0,
    maxLimit: 1000,
    flatPad: 10,
    iconPath: 'M8 3h8m-6 0v7L4 19q-1 2 2 2h12q3 0 2-2l-6-9V3M8 14h8m-5 3h.2',
  },
  TEMP: {
    key: 'TEMP',
    label: labels.TEMP,
    unit: '°C',
    digits: 1,
    minLimit: 0,
    maxLimit: 60,
    flatPad: 1,
    iconPath: 'M9 13V5a3 3 0 0 1 6 0v8a5 5 0 1 1-6 0ZM12 9v9m6-12h3m-3 4h2',
  },
  LEVEL: {
    key: 'LEVEL',
    label: labels.LEVEL,
    unit: '%',
    digits: 1,
    minLimit: 0,
    maxLimit: 100,
    flatPad: 5,
    iconPath: 'M2 10q3-3 7 0t7 0q3-3 6 0M2 15q3-3 7 0t7 0q3-3 6 0M2 20q3-3 7 0t7 0q3-3 6 0M12 2v4m-3-3 3 3 3-3',
  },
};

export const HISTORY_CHANNELS: readonly Channel[] = ['PH', 'TDS', 'TEMP', 'LEVEL'];

export type HistoryPoint = {
  time: number;
  recordedAt: string;
  value: number | null;
  isOfflineSynced: boolean;
  faultCode: string | null;
};

export type PointSummary = {
  total: number;
  validCount: number;
  offlineCount: number;
  faultCount: number;
  faults: HistoryPoint[];
  min: number | null;
  max: number | null;
  avg: number | null;
};

const partsFormatter = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'Asia/Ho_Chi_Minh',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hourCycle: 'h23',
});

function datePartsUtc7(ms: number) {
  const parts = partsFormatter.formatToParts(ms);
  const pick = (type: Intl.DateTimeFormatPartTypes) =>
    parts.find(item => item.type === type)?.value ?? '';
  return {
    day: pick('day'),
    month: pick('month'),
    year: pick('year'),
    hour: pick('hour'),
    minute: pick('minute'),
    second: pick('second'),
  };
}

/** Định dạng đầy đủ theo múi giờ UTC+7 (Asia/Ho_Chi_Minh). */
export function formatFullUtc7(ms: number): string {
  const p = datePartsUtc7(ms);
  return `${p.hour}:${p.minute}:${p.second} ${p.day}/${p.month}/${p.year}`;
}

/** Định dạng nhãn trục X theo độ dài khoảng hiển thị, luôn dùng UTC+7. */
export function formatTickUtc7(ms: number, spanMs: number): string {
  const p = datePartsUtc7(ms);
  if (spanMs <= 10 * 60_000) return `${p.hour}:${p.minute}:${p.second}`;
  if (spanMs <= 24 * 60 * 60_000) return `${p.hour}:${p.minute}`;
  if (spanMs <= 7 * 24 * 60 * 60_000) return `${p.day}/${p.month} ${p.hour}:${p.minute}`;
  return `${p.day}/${p.month}`;
}

/** Định dạng khoảng thời gian hiển thị theo UTC+7. */
export function formatRangeUtc7(fromMs: number, toMs: number): string {
  const a = datePartsUtc7(fromMs);
  const b = datePartsUtc7(toMs);
  const sameDay = a.year === b.year && a.month === b.month && a.day === b.day;
  const start = `${a.hour}:${a.minute} ${a.day}/${a.month}/${a.year}`;
  const end = sameDay
    ? `${b.hour}:${b.minute}`
    : `${b.hour}:${b.minute} ${b.day}/${b.month}/${b.year}`;
  return `${start} – ${end} (UTC+7)`;
}

export function formatValue(channel: Channel, value: number): string {
  return value.toFixed(CHANNEL_META[channel].digits);
}

/** Chuẩn hóa điểm lịch sử từ API, đảm bảo điểm lỗi có value=null không bao giờ thành số. */
export function normalizePoints(raw: TelemetryPoint[]): HistoryPoint[] {
  if (!Array.isArray(raw)) {
    throw new Error('Dữ liệu lịch sử trả về không đúng định dạng mảng.');
  }
  const normalized: HistoryPoint[] = [];
  for (const item of raw) {
    if (!item || typeof item !== 'object') continue;
    const date = item.recordedAt instanceof Date
      ? item.recordedAt
      : new Date(String(item.recordedAt));
    const time = date.getTime();
    if (!Number.isFinite(time)) continue;
    const code = typeof item.faultCode === 'string' ? item.faultCode.trim() : '';
    const value = typeof item.value === 'number' && Number.isFinite(item.value)
      ? item.value
      : null;
    normalized.push({
      time,
      recordedAt: date.toISOString(),
      value,
      isOfflineSynced: item.isOfflineSynced === true,
      faultCode: code || null,
    });
  }
  normalized.sort((a, b) => a.time - b.time);
  return normalized;
}

export function summarizePoints(points: HistoryPoint[]): PointSummary {
  let validCount = 0;
  let offlineCount = 0;
  let sum = 0;
  let min = Infinity;
  let max = -Infinity;
  const faults: HistoryPoint[] = [];
  for (const point of points) {
    if (point.isOfflineSynced) offlineCount++;
    if (point.faultCode !== null || point.value === null) faults.push(point);
    if (point.value !== null) {
      validCount++;
      sum += point.value;
      if (point.value < min) min = point.value;
      if (point.value > max) max = point.value;
    }
  }
  return {
    total: points.length,
    validCount,
    offlineCount,
    faultCount: faults.length,
    faults,
    min: validCount ? min : null,
    max: validCount ? max : null,
    avg: validCount ? sum / validCount : null,
  };
}

export async function describeHistoryError(error: unknown): Promise<string> {
  if (status(error) === 403) {
    return 'Không có quyền xem lịch sử ao này hoặc ao không tồn tại.';
  }
  return describe(error, 'read');
}

export function rangeBounds(range: HistoryRange, nowMs = Date.now()) {
  const option = RANGES.find(item => item.id === range) ?? RANGES[1];
  return { from: new Date(nowMs - option.durationMs), to: new Date(nowMs) };
}
