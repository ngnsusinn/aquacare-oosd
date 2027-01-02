import type { ThresholdRule } from '../../api/generated';
import type { Channel } from '../pond/telemetry';
import { CHANNEL_META, type HistoryPoint } from './model';

export const UTC7_OFFSET_MS = 7 * 60 * 60_000;
export const MIN_ZOOM_SPAN_MS = 10_000;

const ONE_HOUR_MS = 60 * 60_000;
const ONE_DAY_MS = 24 * ONE_HOUR_MS;
const SEVEN_DAYS_MS = 7 * ONE_DAY_MS;
const THIRTY_DAYS_MS = 30 * ONE_DAY_MS;
const MAX_DOWNSAMPLED_POINTS = 360;
const BUCKET_GAP_FACTOR = 1.5;
const RAW_GAP_FACTOR = 2.5;
const RAW_GAP_MIN_EXTRA_MS = 1_000;

export type SliceOptions = {
  fullFrom?: number;
  bucketMs?: number | null;
};

export type YDomain = {
  min: number;
  max: number;
  ticks: number[];
  showThresholdMin: boolean;
  showThresholdMax: boolean;
};

export type LineRun = {
  offline: boolean;
  points: HistoryPoint[];
};

export type OfflineBand = {
  start: number;
  end: number;
  isolated: boolean;
};

const TIME_STEPS_MS = [
  10_000,
  30_000,
  60_000,
  5 * 60_000,
  15 * 60_000,
  30 * 60_000,
  60 * 60_000,
  2 * 60 * 60_000,
  6 * 60 * 60_000,
  12 * 60 * 60_000,
  24 * 60 * 60_000,
  2 * 24 * 60 * 60_000,
  5 * 24 * 60 * 60_000,
  7 * 24 * 60 * 60_000,
];

function niceStep(rawRange: number, targetCount: number): number {
  const rough = Math.max(rawRange / Math.max(1, targetCount), 1e-6);
  const magnitude = 10 ** Math.floor(Math.log10(rough));
  const fraction = rough / magnitude;
  if (fraction <= 1) return magnitude;
  if (fraction <= 2) return 2 * magnitude;
  if (fraction <= 2.5) return 2.5 * magnitude;
  if (fraction <= 5) return 5 * magnitude;
  return 10 * magnitude;
}

function roundDecimal(value: number): number {
  return Number(value.toPrecision(12));
}

/**
 * Tính miền trục Y chỉ dựa trên điểm hợp lệ (value !== null).
 * Tuyệt đối không biến điểm lỗi null thành 0 hoặc làm lệch tỷ lệ đồ thị.
 */
export function computeYDomain(
  points: HistoryPoint[],
  channel: Channel,
  threshold?: ThresholdRule,
): YDomain | null {
  let min = Infinity;
  let max = -Infinity;
  for (const point of points) {
    if (point.value === null) continue;
    if (point.value < min) min = point.value;
    if (point.value > max) max = point.value;
  }
  if (!Number.isFinite(min) || !Number.isFinite(max)) return null;

  const meta = CHANNEL_META[channel];
  let low: number;
  let high: number;
  if (min === max) {
    low = min - meta.flatPad;
    high = max + meta.flatPad;
  } else {
    const pad = (max - min) * 0.1;
    low = min - pad;
    high = max + pad;
  }

  // Giữ không âm khi dữ liệu gốc hợp lệ; không cắt mất điểm bất thường ngoài giới hạn.
  if (min >= meta.minLimit && low < meta.minLimit) low = meta.minLimit;
  if (max <= meta.maxLimit && high > meta.maxLimit) high = meta.maxLimit;

  const step = niceStep(high - low, 4);
  const domainMin = roundDecimal(
    min >= meta.minLimit ? Math.max(meta.minLimit, Math.floor(low / step) * step) : Math.floor(low / step) * step,
  );
  let domainMax = roundDecimal(
    max <= meta.maxLimit ? Math.min(meta.maxLimit, Math.ceil(high / step) * step) : Math.ceil(high / step) * step,
  );
  if (domainMax <= domainMin) domainMax = roundDecimal(domainMin + step);

  const ticks: number[] = [];
  for (let current = domainMin; current <= domainMax + step * 1e-6 && ticks.length < 8; current += step) {
    ticks.push(roundDecimal(current));
  }
  if (ticks[ticks.length - 1] !== domainMax) ticks.push(domainMax);

  return {
    min: domainMin,
    max: domainMax,
    ticks,
    showThresholdMin: threshold != null && Number.isFinite(threshold.min)
      && threshold.min >= domainMin && threshold.min <= domainMax,
    showThresholdMax: threshold != null && Number.isFinite(threshold.max)
      && threshold.max >= domainMin && threshold.max <= domainMax,
  };
}

/** Sinh các mốc thời gian căn theo giờ tường UTC+7 để tick ngày luôn rơi đúng 00:00. */
export function buildTimeTicks(fromMs: number, toMs: number, maxTicks = 5): number[] {
  const span = toMs - fromMs;
  if (!Number.isFinite(span) || span <= 0) return [];
  const step = TIME_STEPS_MS.find(candidate => span / candidate <= maxTicks)
    ?? TIME_STEPS_MS[TIME_STEPS_MS.length - 1];
  const firstLocal = Math.ceil((fromMs + UTC7_OFFSET_MS) / step) * step;
  const ticks: number[] = [];
  for (let local = firstLocal; local - UTC7_OFFSET_MS <= toMs && ticks.length < maxTicks + 2; local += step) {
    ticks.push(local - UTC7_OFFSET_MS);
  }
  return ticks.length ? ticks : [fromMs, toMs];
}

function bucketSecondsForMaxPoints(
  fromMs: number,
  toMs: number,
  unitSeconds: number,
  maxPoints = MAX_DOWNSAMPLED_POINTS,
): number {
  const spanSeconds = Math.ceil((toMs - fromMs) / 1000);
  const needed = Math.ceil(spanSeconds / maxPoints);
  let bucketSeconds = Math.max(unitSeconds, Math.ceil(needed / unitSeconds) * unitSeconds);
  const fromSec = Math.floor(fromMs / 1000);
  const toSec = Math.floor(toMs / 1000);
  while (Math.floor(toSec / bucketSeconds) - Math.floor(fromSec / bucketSeconds) + 1 > maxPoints) {
    bucketSeconds += unitSeconds;
  }
  return bucketSeconds;
}

function lowerMedianPositiveDelta(points: HistoryPoint[]): number | null {
  const deltas: number[] = [];
  for (let i = 1; i < points.length; i++) {
    const delta = points[i].time - points[i - 1].time;
    if (delta > 0) deltas.push(delta);
  }
  if (!deltas.length) return null;
  deltas.sort((a, b) => a - b);
  return deltas[Math.floor((deltas.length - 1) / 2)];
}

/**
 * Suy ra độ rộng bucket (ms) khớp chính sách gộp mẫu của TelemetryHistoryService (OOP-38),
 * trả null nếu chuỗi là mẫu thô.
 */
export function resolveBucketMs(
  fullFrom: number,
  fullTo: number,
  points: HistoryPoint[],
): number | null {
  const span = fullTo - fullFrom;
  if (!Number.isFinite(span) || span <= 0) return null;
  if (span > THIRTY_DAYS_MS) return bucketSecondsForMaxPoints(fullFrom, fullTo, 3600) * 1000;
  if (span > SEVEN_DAYS_MS) return 2 * ONE_HOUR_MS;
  if (span > ONE_DAY_MS) return 30 * 60_000;

  const expectedMs = span > ONE_HOUR_MS
    ? 5 * 60_000
    : Math.max(60_000, bucketSecondsForMaxPoints(fullFrom, fullTo, 60) * 1000);
  const maxBuckets = Math.floor(Math.floor(fullTo / 1000) / (expectedMs / 1000))
    - Math.floor(Math.floor(fullFrom / 1000) / (expectedMs / 1000)) + 1;
  if (points.length > maxBuckets) return null;
  if (points.some(point => point.time < fullFrom)) return expectedMs;
  if (points.length < 2 || !points.every(point => point.time % expectedMs === 0)) return null;
  return lowerMedianPositiveDelta(points) === expectedMs ? expectedMs : null;
}

/**
 * Ngưỡng khoảng trống lớn nhất còn nối liền hai mẫu liên tiếp:
 * - Chuỗi gộp mẫu: > 1.5x độ rộng bucket (chỉ cần thiếu 1 bucket là ngắt).
 * - Chuỗi mẫu thô: > max(2.5x nhịp trung vị dưới, nhịp + 1s).
 */
export function resolveMaxGapMs(
  points: HistoryPoint[],
  bucketMs: number | null,
): number | null {
  if (bucketMs !== null && bucketMs > 0) return bucketMs * BUCKET_GAP_FACTOR;
  if (points.length < 3) return null;
  const median = lowerMedianPositiveDelta(points);
  if (median === null) return null;
  return Math.max(median * RAW_GAP_FACTOR, median + RAW_GAP_MIN_EXTRA_MS);
}

/**
 * Chia chuỗi điểm hợp lệ thành các đoạn vẽ đường liên tục, ngắt đứt hoàn toàn tại điểm value=null
 * hoặc khi khoảng trống giữa hai mẫu vượt quá ngưỡng mất mẫu (kênh tắt lấy mẫu / thiếu bucket).
 * Đoạn nối hai điểm gửi bù liên tiếp được đánh dấu offline=true để vẽ nét đứt riêng.
 */
export function buildLineRuns(
  points: HistoryPoint[],
  maxGapMs: number | null = null,
): {
  runs: LineRun[];
  isolatedPoints: HistoryPoint[];
} {
  const runs: LineRun[] = [];
  const isolatedPoints: HistoryPoint[] = [];
  let currentRun: LineRun | null = null;
  let prevValid: HistoryPoint | null = null;
  let prevConnected = false;

  for (const point of points) {
    if (point.value === null) {
      if (prevValid && !prevConnected) isolatedPoints.push(prevValid);
      currentRun = null;
      prevValid = null;
      prevConnected = false;
      continue;
    }
    if (prevValid) {
      const hasGap = maxGapMs !== null && point.time - prevValid.time > maxGapMs;
      if (hasGap) {
        if (!prevConnected) isolatedPoints.push(prevValid);
        currentRun = null;
        prevConnected = false;
      } else {
        const offline = prevValid.isOfflineSynced && point.isOfflineSynced;
        if (currentRun && currentRun.offline === offline) {
          currentRun.points.push(point);
        } else {
          currentRun = { offline, points: [prevValid, point] };
          runs.push(currentRun);
        }
        prevConnected = true;
      }
    } else {
      prevConnected = false;
    }
    prevValid = point;
  }
  if (prevValid && !prevConnected) isolatedPoints.push(prevValid);
  return { runs, isolatedPoints };
}

/** Gom các cụm điểm isOfflineSynced liên tiếp (không vượt ngưỡng khoảng trống) thành dải nền gạch chéo. */
export function buildOfflineBands(
  points: HistoryPoint[],
  maxGapMs: number | null = null,
): OfflineBand[] {
  const bands: OfflineBand[] = [];
  let start: number | null = null;
  let end = 0;

  for (const point of points) {
    if (point.isOfflineSynced) {
      if (start === null) {
        start = point.time;
      } else if (maxGapMs !== null && point.time - end > maxGapMs) {
        bands.push({ start, end, isolated: start === end });
        start = point.time;
      }
      end = point.time;
    } else if (start !== null) {
      bands.push({ start, end, isolated: start === end });
      start = null;
    }
  }
  if (start !== null) bands.push({ start, end, isolated: start === end });
  return bands;
}

/** Tìm điểm gần nhất theo thời gian hiển thị (có kẹp biên trái viewFrom cho bucket đầu) bằng tìm kiếm nhị phân O(log n). */
export function findNearestPoint(
  points: HistoryPoint[],
  targetTimeMs: number,
  clampFromMs = -Infinity,
): number {
  const count = points.length;
  if (!count) return -1;
  const timeOf = (index: number) => Math.max(clampFromMs, points[index].time);
  let low = 0;
  let high = count - 1;
  while (low < high) {
    const mid = (low + high) >> 1;
    if (timeOf(mid) < targetTimeMs) low = mid + 1;
    else high = mid;
  }
  if (low === 0) return 0;
  const prevDiff = Math.abs(timeOf(low - 1) - targetTimeMs);
  const currDiff = Math.abs(timeOf(low) - targetTimeMs);
  return prevDiff <= currDiff ? low - 1 : low;
}

/**
 * Lọc các điểm nằm trong [fromMs, toMs], đồng thời giữ lại bucket biên đầu do API gộp mẫu
 * (recordedAt < fromMs nhưng chứa mẫu thuộc [fromMs, toMs]).
 */
export function sliceVisiblePoints(
  points: HistoryPoint[],
  fromMs: number,
  toMs: number,
  options?: SliceOptions,
): HistoryPoint[] {
  const keepBeforeFullFrom = options?.fullFrom !== undefined && fromMs <= options.fullFrom;
  const bucketMs = options?.bucketMs ?? 0;
  return points.filter(point => {
    if (point.time > toMs) return false;
    if (point.time >= fromMs) return true;
    if (keepBeforeFullFrom) return true;
    return bucketMs > 0 && point.time + bucketMs > fromMs;
  });
}

/** Kẹp cửa sổ thu phóng trong phạm vi đã tải [fullFrom, fullTo]. */
export function clampZoomWindow(
  nextFrom: number,
  nextTo: number,
  fullFrom: number,
  fullTo: number,
  minSpanMs = MIN_ZOOM_SPAN_MS,
): [number, number] {
  const fullSpan = fullTo - fullFrom;
  if (fullSpan <= 0) return [fullFrom, fullTo];
  const minSpan = Math.min(minSpanMs, fullSpan);
  let start = Math.min(nextFrom, nextTo);
  let end = Math.max(nextFrom, nextTo);
  let span = end - start;
  if (span >= fullSpan) return [fullFrom, fullTo];
  if (span < minSpan) {
    const center = (start + end) / 2;
    start = center - minSpan / 2;
    end = center + minSpan / 2;
    span = minSpan;
  }
  if (start < fullFrom) {
    start = fullFrom;
    end = fullFrom + span;
  } else if (end > fullTo) {
    end = fullTo;
    start = fullTo - span;
  }
  return [Math.round(start), Math.round(end)];
}
