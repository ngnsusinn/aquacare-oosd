import { Fragment, useEffect, useId, useMemo, useRef, useState, type KeyboardEvent, type PointerEvent } from 'react';
import type { SensorChannelConfig } from '../../api/generated';
import type { Channel } from '../pond/telemetry';
import {
  buildLineRuns,
  buildOfflineBands,
  buildTimeTicks,
  clampZoomWindow,
  computeYDomain,
  findNearestPoint,
  resolveBucketMs,
  resolveMaxGapMs,
  sliceVisiblePoints,
} from './chartMath';
import {
  CHANNEL_META,
  formatFullUtc7,
  formatTickUtc7,
  formatValue,
  summarizePoints,
  type HistoryPoint,
} from './model';

type Props = {
  channel: Channel;
  status: 'loading' | 'ready' | 'error';
  points: HistoryPoint[];
  error: string;
  sensor?: SensorChannelConfig;
  hasMac: boolean;
  fullFrom: number;
  fullTo: number;
  viewFrom: number;
  viewTo: number;
  isZoomed: boolean;
  onZoom: (from: number, to: number) => void;
  onRetry: () => void;
};

const SVG_HEIGHT = 248;
const PLOT_TOP = 18;
const PLOT_BOTTOM = 180;
const PLOT_HEIGHT = PLOT_BOTTOM - PLOT_TOP;
const FAULT_TOP = 180;
const FAULT_BOTTOM = 212;
const FAULT_Y = 196;
const PLOT_LEFT = 62;
const PLOT_RIGHT_PAD = 18;
const MAX_FAULT_ROWS = 100;

function formatFaultCode(code: string) {
  return code.split('_').map((part, i) => (
    <Fragment key={i}>{i > 0 && <>_<wbr/></>}{part}</Fragment>
  ));
}

function formatAxisTick(value: number, digits: number) {
  if (digits === 0) return Number.isInteger(value) ? value.toFixed(0) : value.toFixed(1);
  return value.toFixed(digits);
}

function trianglePath(cx: number, cy: number, size: number) {
  return `M${cx.toFixed(1)},${(cy - size).toFixed(1)} L${(cx + size).toFixed(1)},${(cy + size * 0.85).toFixed(1)} L${(cx - size).toFixed(1)},${(cy + size * 0.85).toFixed(1)} Z`;
}

export default function TelemetryChart({
  channel,
  status,
  points,
  error,
  sensor,
  hasMac,
  fullFrom,
  fullTo,
  viewFrom,
  viewTo,
  isZoomed,
  onZoom,
  onRetry,
}: Props) {
  const meta = CHANNEL_META[channel];
  const uid = useId().replace(/:/g, '');
  const patternId = `hx-hatch-${uid}`;
  const clipId = `hx-clip-${uid}`;
  const markerClipId = `hx-mclip-${uid}`;
  const plotRef = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(560);
  const [hoverIndex, setHoverIndex] = useState<number | null>(null);
  const [pinnedIndex, setPinnedIndex] = useState<number | null>(null);
  const [drag, setDrag] = useState<{ startX: number; currentX: number } | null>(null);
  const dragRef = useRef<{ startX: number; currentX: number; moved: boolean } | null>(null);

  useEffect(() => {
    const node = plotRef.current;
    if (!node) return;
    const update = () => setWidth(Math.max(260, Math.round(node.clientWidth || node.getBoundingClientRect().width)));
    update();
    const observer = new ResizeObserver(update);
    observer.observe(node);
    return () => observer.disconnect();
  }, []);

  useEffect(() => {
    setHoverIndex(null);
    setPinnedIndex(null);
  }, [points, viewFrom, viewTo]);

  const bucketMs = useMemo(
    () => resolveBucketMs(fullFrom, fullTo, points),
    [fullFrom, fullTo, points],
  );
  const maxGapMs = useMemo(
    () => resolveMaxGapMs(points, bucketMs),
    [points, bucketMs],
  );
  const visiblePoints = useMemo(
    () => sliceVisiblePoints(points, viewFrom, viewTo, { fullFrom, bucketMs }),
    [points, viewFrom, viewTo, fullFrom, bucketMs],
  );
  const summary = useMemo(() => summarizePoints(visiblePoints), [visiblePoints]);
  const domain = useMemo(
    () => computeYDomain(visiblePoints, channel, sensor?.threshold),
    [visiblePoints, channel, sensor?.threshold],
  );
  const { runs, isolatedSet } = useMemo(() => {
    const result = buildLineRuns(visiblePoints, maxGapMs);
    return { runs: result.runs, isolatedSet: new Set(result.isolatedPoints) };
  }, [visiblePoints, maxGapMs]);
  const offlineBands = useMemo(
    () => buildOfflineBands(visiblePoints, maxGapMs),
    [visiblePoints, maxGapMs],
  );
  const viewSpan = Math.max(1, viewTo - viewFrom);
  const plotRight = Math.max(PLOT_LEFT + 60, width - PLOT_RIGHT_PAD);
  const plotWidth = plotRight - PLOT_LEFT;
  const maxTimeTicks = width < 380 ? 3 : width < 520 ? 4 : 5;
  const timeTicks = useMemo(
    () => buildTimeTicks(viewFrom, viewTo, maxTimeTicks),
    [viewFrom, viewTo, maxTimeTicks],
  );

  // Bucket biên đầu (recordedAt < viewFrom) được đặt đúng ở mép trái PLOT_LEFT khi vẽ.
  const toX = (time: number) => {
    const clamped = Math.max(viewFrom, Math.min(viewTo, time));
    return PLOT_LEFT + ((clamped - viewFrom) / viewSpan) * plotWidth;
  };
  const toY = (value: number) => {
    if (!domain) return PLOT_BOTTOM;
    return PLOT_BOTTOM - ((value - domain.min) / (domain.max - domain.min)) * PLOT_HEIGHT;
  };
  const clientToLocalX = (clientX: number) => {
    const node = plotRef.current;
    if (!node) return PLOT_LEFT;
    const rect = node.getBoundingClientRect();
    return Math.max(PLOT_LEFT, Math.min(plotRight, clientX - rect.left - node.clientLeft));
  };
  const localXToTime = (x: number) => viewFrom + ((x - PLOT_LEFT) / plotWidth) * viewSpan;

  const activeIndex = hoverIndex ?? pinnedIndex;
  const activePoint = activeIndex !== null && activeIndex >= 0 && activeIndex < visiblePoints.length
    ? visiblePoints[activeIndex]
    : null;

  const showOnlineDots = visiblePoints.length <= 120;
  const showOfflineSquares = visiblePoints.length <= 360;
  const disabled = sensor?.isSamplingEnabled === false;
  const pendingSync = sensor?.syncStatus === 'PENDING_SYNC';
  const hidden = sensor?.isHidden === true;
  const faultOnly = status === 'ready' && visiblePoints.length > 0 && summary.validCount === 0;
  const empty = status === 'ready' && visiblePoints.length === 0;

  function onPointerDown(event: PointerEvent<SVGSVGElement>) {
    if (event.button !== 0 || status !== 'ready' || !visiblePoints.length) return;
    const x = clientToLocalX(event.clientX);
    event.currentTarget.setPointerCapture(event.pointerId);
    dragRef.current = { startX: x, currentX: x, moved: false };
    setDrag({ startX: x, currentX: x });
  }

  function onPointerMove(event: PointerEvent<SVGSVGElement>) {
    if (status !== 'ready' || !visiblePoints.length) return;
    const x = clientToLocalX(event.clientX);
    if (dragRef.current) {
      const moved = dragRef.current.moved || Math.abs(x - dragRef.current.startX) >= 8;
      dragRef.current = { startX: dragRef.current.startX, currentX: x, moved };
      if (moved) setDrag({ startX: dragRef.current.startX, currentX: x });
    }
    const index = findNearestPoint(visiblePoints, localXToTime(x), viewFrom);
    setHoverIndex(index >= 0 ? index : null);
  }

  function finishPointer(event: PointerEvent<SVGSVGElement>, cancelled: boolean) {
    const active = dragRef.current;
    dragRef.current = null;
    setDrag(null);
    if (event.currentTarget.hasPointerCapture(event.pointerId)) {
      event.currentTarget.releasePointerCapture(event.pointerId);
    }
    if (!active || cancelled) return;
    if (active.moved) {
      const [from, to] = clampZoomWindow(
        localXToTime(active.startX),
        localXToTime(active.currentX),
        fullFrom,
        fullTo,
      );
      setPinnedIndex(null);
      onZoom(from, to);
    } else {
      const index = findNearestPoint(visiblePoints, localXToTime(active.currentX), viewFrom);
      setPinnedIndex(prev => (prev === index ? null : index >= 0 ? index : null));
    }
  }

  const wheelStateRef = useRef({
    enabled: false,
    viewFrom,
    viewTo,
    fullFrom,
    fullTo,
    plotRight,
    onZoom,
  });
  useEffect(() => {
    wheelStateRef.current = {
      enabled: status === 'ready' && visiblePoints.length > 0,
      viewFrom,
      viewTo,
      fullFrom,
      fullTo,
      plotRight,
      onZoom,
    };
  }, [status, visiblePoints.length, viewFrom, viewTo, fullFrom, fullTo, plotRight, onZoom]);

  // Đăng ký listener wheel không thụ động để Chromium thực sự tôn trọng preventDefault khi Ctrl/Cmd + cuộn.
  useEffect(() => {
    const node = plotRef.current;
    if (!node) return;
    const handleWheel = (event: globalThis.WheelEvent) => {
      const state = wheelStateRef.current;
      if (!event.ctrlKey && !event.metaKey) return;
      if (!state.enabled) return;
      event.preventDefault();
      const rect = node.getBoundingClientRect();
      const x = Math.max(PLOT_LEFT, Math.min(state.plotRight, event.clientX - rect.left - node.clientLeft));
      const span = Math.max(1, state.viewTo - state.viewFrom);
      const widthPx = Math.max(1, state.plotRight - PLOT_LEFT);
      const anchorTime = state.viewFrom + ((x - PLOT_LEFT) / widthPx) * span;
      const ratio = (anchorTime - state.viewFrom) / span;
      const factor = event.deltaY < 0 ? 0.7 : 1.4;
      const nextSpan = span * factor;
      const [from, to] = clampZoomWindow(
        anchorTime - ratio * nextSpan,
        anchorTime + (1 - ratio) * nextSpan,
        state.fullFrom,
        state.fullTo,
      );
      state.onZoom(from, to);
    };
    node.addEventListener('wheel', handleWheel, { passive: false });
    return () => node.removeEventListener('wheel', handleWheel);
  }, []);

  function onKeyDown(event: KeyboardEvent<HTMLDivElement>) {
    if (status !== 'ready' || !visiblePoints.length) return;
    if (event.key === 'ArrowRight') {
      event.preventDefault();
      setHoverIndex(null);
      setPinnedIndex(prev => prev === null ? 0 : Math.min(visiblePoints.length - 1, prev + 1));
    } else if (event.key === 'ArrowLeft') {
      event.preventDefault();
      setHoverIndex(null);
      setPinnedIndex(prev => prev === null ? visiblePoints.length - 1 : Math.max(0, prev - 1));
    } else if (event.key === 'Home') {
      event.preventDefault();
      setHoverIndex(null);
      setPinnedIndex(0);
    } else if (event.key === 'End') {
      event.preventDefault();
      setHoverIndex(null);
      setPinnedIndex(visiblePoints.length - 1);
    } else if (event.key === 'Escape') {
      setHoverIndex(null);
      setPinnedIndex(null);
    }
  }

  const linePath = (pts: HistoryPoint[]) =>
    pts.map((pt, i) => `${i === 0 ? 'M' : 'L'}${toX(pt.time).toFixed(1)},${toY(pt.value!).toFixed(1)}`).join(' ');

  const ariaLabel = `Biểu đồ ${meta.label} (${meta.unit}): ${summary.validCount} điểm hợp lệ, `
    + `${summary.offlineCount} điểm gửi bù offline, ${summary.faultCount} điểm lỗi đầu dò.`;

  const brushLeft = drag ? Math.min(drag.startX, drag.currentX) : 0;
  const brushWidth = drag ? Math.abs(drag.currentX - drag.startX) : 0;
  const shownFaults = summary.faults.slice(Math.max(0, summary.faults.length - MAX_FAULT_ROWS));

  return (
    <article className="hx-card" aria-label={`Biểu đồ ${meta.label}`}>
      <header className="hx-card-head">
        <div className="hx-title">
          <span className="hx-icon" aria-hidden="true">
            <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor"
              strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round">
              <path d={meta.iconPath}/>
            </svg>
          </span>
          <div>
            <h2>{meta.label}</h2>
            <span className="hx-unit">{meta.unit}</span>
          </div>
        </div>
        <div className="hx-badges">
          {disabled && (
            <span className="hx-badge hx-badge-dashed">
              {pendingSync ? 'Chờ đồng bộ tắt' : 'Đang tắt lấy mẫu'}
            </span>
          )}
          {!disabled && pendingSync && (
            <span className="hx-badge hx-badge-dashed">Chờ đồng bộ</span>
          )}
          {hidden && <span className="hx-badge">Thẻ đang ẩn</span>}
          {sensor?.threshold && (
            <span className="hx-badge">
              Ngưỡng {sensor.threshold.min}–{sensor.threshold.max} {meta.unit}
            </span>
          )}
          {summary.offlineCount > 0 && (
            <span className="hx-badge hx-badge-offline">{summary.offlineCount} điểm gửi bù</span>
          )}
          {summary.faultCount > 0 && (
            <span className="hx-badge hx-badge-fault">{summary.faultCount} điểm lỗi</span>
          )}
        </div>
      </header>

      <dl className="hx-stats">
        <div>
          <dt>Thấp nhất</dt>
          <dd>{summary.min !== null ? `${formatValue(channel, summary.min)} ${meta.unit}` : '—'}</dd>
        </div>
        <div>
          <dt>Trung bình</dt>
          <dd>{summary.avg !== null ? `${formatValue(channel, summary.avg)} ${meta.unit}` : '—'}</dd>
        </div>
        <div>
          <dt>Cao nhất</dt>
          <dd>{summary.max !== null ? `${formatValue(channel, summary.max)} ${meta.unit}` : '—'}</dd>
        </div>
        <div>
          <dt>Số điểm</dt>
          <dd>{summary.total}</dd>
        </div>
      </dl>

      <div
        className="hx-plot"
        ref={plotRef}
        tabIndex={status === 'ready' && visiblePoints.length > 0 ? 0 : undefined}
        onKeyDown={onKeyDown}
        aria-label={ariaLabel}
      >
        {status === 'loading' && (
          <div className="hx-state" role="status">
            <strong>Đang tải {meta.label}…</strong>
          </div>
        )}

        {status === 'error' && (
          <div className="hx-state hx-state-error" role="alert">
            <strong>Chưa tải được dữ liệu {meta.label}</strong>
            <p>{error}</p>
            <button type="button" className="btn" onClick={onRetry}>Thử lại</button>
          </div>
        )}

        {empty && (
          <div className="hx-state" role="status">
            <strong>
              {points.length > 0 && isZoomed
                ? 'Không có mẫu trong khoảng đang phóng to.'
                : 'Chưa có dữ liệu trong khoảng này.'}
            </strong>
            <p>
              {points.length > 0 && isZoomed
                ? 'Thu nhỏ hoặc đặt lại thu phóng để xem phần còn lại.'
                : disabled
                  ? 'Kênh này đang tắt lấy mẫu. Dữ liệu trước đó (nếu có) sẽ hiện ở đây.'
                  : hidden
                    ? 'Thẻ đang ẩn trên bảng điều khiển nhưng hệ thống vẫn ghi dữ liệu khi bo hoạt động.'
                    : !hasMac
                      ? 'Ao chưa gắn bo điều khiển.'
                      : 'Khi bo gửi số đo, biểu đồ sẽ hiển thị tại đây.'}
            </p>
          </div>
        )}

        {faultOnly && (
          <p className="hx-fault-only-msg" role="status">
            Tất cả mẫu trong khoảng này đều báo lỗi đầu dò. Không vẽ đường số liệu.
          </p>
        )}

        {status === 'ready' && visiblePoints.length > 0 && (
          <svg
            className="hx-svg"
            width={width}
            height={SVG_HEIGHT}
            viewBox={`0 0 ${width} ${SVG_HEIGHT}`}
            role="img"
            aria-label={ariaLabel}
            onPointerDown={onPointerDown}
            onPointerMove={onPointerMove}
            onPointerUp={e => finishPointer(e, false)}
            onPointerCancel={e => finishPointer(e, true)}
            onPointerLeave={() => { if (!dragRef.current) setHoverIndex(null); }}
          >
            <defs>
              <pattern id={patternId} width="8" height="8" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
                <rect width="8" height="8" fill="rgba(11, 43, 92, 0.06)"/>
                <line x1="0" y1="0" x2="0" y2="8" stroke="rgba(11, 43, 92, 0.28)" strokeWidth="2"/>
              </pattern>
              <clipPath id={clipId}>
                <rect x={PLOT_LEFT} y={PLOT_TOP - 4} width={plotWidth} height={FAULT_BOTTOM - PLOT_TOP + 6}/>
              </clipPath>
              <clipPath id={markerClipId}>
                <rect x={PLOT_LEFT - 10} y={PLOT_TOP - 8} width={plotWidth + 20} height={FAULT_BOTTOM - PLOT_TOP + 16}/>
              </clipPath>
            </defs>

            <g clipPath={`url(#${clipId})`}>
              {offlineBands.map((band, index) => {
                const rawStart = toX(band.start);
                const rawEnd = toX(band.end);
                const rawW = rawEnd - rawStart;
                const bandWidth = Math.max(12, rawW);
                const center = (rawStart + rawEnd) / 2;
                const x = bandWidth > rawW
                  ? Math.max(PLOT_LEFT, Math.min(plotRight - bandWidth, center - bandWidth / 2))
                  : rawStart;
                return (
                  <rect
                    key={index}
                    x={x}
                    y={PLOT_TOP}
                    width={bandWidth}
                    height={FAULT_BOTTOM - PLOT_TOP}
                    fill={`url(#${patternId})`}
                  />
                );
              })}
            </g>

            {domain && domain.ticks.map(tick => {
              const y = toY(tick);
              return (
                <g key={tick}>
                  <line
                    x1={PLOT_LEFT}
                    y1={y}
                    x2={plotRight}
                    y2={y}
                    stroke="rgba(11, 43, 92, 0.14)"
                    strokeWidth="1"
                  />
                  <text
                    x={PLOT_LEFT - 12}
                    y={y + 4}
                    textAnchor="end"
                    className="hx-axis-text"
                  >
                    {formatAxisTick(tick, meta.digits)}
                  </text>
                </g>
              );
            })}

            {domain && sensor?.threshold && domain.showThresholdMin && (
              <line
                x1={PLOT_LEFT}
                y1={toY(sensor.threshold.min)}
                x2={plotRight}
                y2={toY(sensor.threshold.min)}
                stroke="var(--navy)"
                strokeWidth="1.2"
                strokeDasharray="2 4"
                opacity="0.7"
              />
            )}
            {domain && sensor?.threshold && domain.showThresholdMax && (
              <line
                x1={PLOT_LEFT}
                y1={toY(sensor.threshold.max)}
                x2={plotRight}
                y2={toY(sensor.threshold.max)}
                stroke="var(--navy)"
                strokeWidth="1.2"
                strokeDasharray="2 4"
                opacity="0.7"
              />
            )}

            <line x1={PLOT_LEFT} y1={FAULT_TOP} x2={plotRight} y2={FAULT_TOP} stroke="var(--navy)" strokeWidth="1" opacity="0.45"/>
            <text x={PLOT_LEFT - 12} y={FAULT_Y + 4} textAnchor="end" className="hx-axis-text hx-rail-label">
              Lỗi
            </text>
            <line x1={PLOT_LEFT} y1={FAULT_BOTTOM} x2={plotRight} y2={FAULT_BOTTOM} stroke="var(--navy)" strokeWidth="1.2"/>

            {timeTicks.map(tick => {
              const x = toX(tick);
              const anchor = x < PLOT_LEFT + 30 ? 'start' : x > plotRight - 30 ? 'end' : 'middle';
              return (
                <g key={tick}>
                  <line x1={x} y1={FAULT_BOTTOM} x2={x} y2={FAULT_BOTTOM + 5} stroke="var(--navy)" strokeWidth="1"/>
                  <text x={x} y={FAULT_BOTTOM + 20} textAnchor={anchor} className="hx-axis-text">
                    {formatTickUtc7(tick, viewSpan)}
                  </text>
                </g>
              );
            })}

            <g clipPath={`url(#${clipId})`}>
              {domain && runs.map((run, index) => {
                const d = linePath(run.points);
                if (run.offline) {
                  return (
                    <g key={index}>
                      <path d={d} fill="none" stroke="#fff" strokeWidth="5" strokeLinejoin="round" strokeLinecap="round"/>
                      <path d={d} fill="none" stroke="var(--navy)" strokeWidth="2.5" strokeDasharray="6 4"
                        strokeLinejoin="round" strokeLinecap="round"/>
                    </g>
                  );
                }
                return (
                  <path key={index} d={d} fill="none" stroke="var(--navy)" strokeWidth="2"
                    strokeLinejoin="round" strokeLinecap="round"/>
                );
              })}

              {drag && brushWidth >= 8 && (
                <rect
                  x={brushLeft}
                  y={PLOT_TOP}
                  width={brushWidth}
                  height={FAULT_BOTTOM - PLOT_TOP}
                  fill="rgba(11, 43, 92, 0.14)"
                  stroke="var(--navy)"
                  strokeWidth="1"
                  strokeDasharray="4 3"
                />
              )}
            </g>

            {/* Nới biên ngang 10px cho điểm/tam giác/vòng chọn để bucket biên trái không bị cắt nửa. */}
            <g clipPath={`url(#${markerClipId})`}>
              {domain && visiblePoints.map((point, index) => {
                if (point.value === null) return null;
                const x = toX(point.time);
                const y = toY(point.value);
                const isIsolated = isolatedSet.has(point);
                const mixedFault = point.faultCode !== null;
                if (point.isOfflineSynced) {
                  if (!showOfflineSquares && !isIsolated && !mixedFault) return null;
                  return (
                    <g key={index}>
                      {mixedFault && <circle cx={x} cy={y} r="6.5" fill="none" stroke="var(--navy)" strokeWidth="1.4" strokeDasharray="2 2"/>}
                      <rect x={x - 3.2} y={y - 3.2} width="6.4" height="6.4" fill="#fff" stroke="var(--navy)" strokeWidth="1.8"/>
                    </g>
                  );
                }
                if (!showOnlineDots && !isIsolated && !mixedFault) return null;
                return (
                  <g key={index}>
                    {mixedFault && <circle cx={x} cy={y} r="6.5" fill="none" stroke="var(--navy)" strokeWidth="1.4" strokeDasharray="2 2"/>}
                    <circle cx={x} cy={y} r="2.8" fill="var(--navy)"/>
                  </g>
                );
              })}

              {visiblePoints.map((point, index) => {
                if (point.faultCode === null && point.value !== null) return null;
                const x = toX(point.time);
                const nullValue = point.value === null;
                return (
                  <path
                    key={`f-${index}`}
                    d={trianglePath(x, FAULT_Y, nullValue ? 6 : 5)}
                    fill={nullValue ? 'var(--navy)' : '#fff'}
                    stroke="var(--navy)"
                    strokeWidth="1.7"
                    strokeLinejoin="round"
                  />
                );
              })}

              {activePoint && (
                <g className="hx-active">
                  <line
                    x1={toX(activePoint.time)}
                    y1={PLOT_TOP}
                    x2={toX(activePoint.time)}
                    y2={FAULT_BOTTOM}
                    stroke="var(--navy)"
                    strokeWidth="1.2"
                    strokeDasharray="3 3"
                  />
                  {activePoint.value !== null && domain && (
                    <circle
                      cx={toX(activePoint.time)}
                      cy={toY(activePoint.value)}
                      r="5.5"
                      fill="#fff"
                      stroke="var(--navy)"
                      strokeWidth="2.5"
                    />
                  )}
                  {(activePoint.faultCode !== null || activePoint.value === null) && (
                    <circle
                      cx={toX(activePoint.time)}
                      cy={FAULT_Y}
                      r="8.5"
                      fill="none"
                      stroke="var(--navy)"
                      strokeWidth="2"
                    />
                  )}
                </g>
              )}
            </g>
          </svg>
        )}
      </div>

      <div className="hx-inspector" role="status" aria-live="polite">
        {activePoint ? (
          <>
            <time dateTime={activePoint.recordedAt}>
              {formatFullUtc7(activePoint.time)} (UTC+7)
            </time>
            <strong className="hx-inspector-val">
              {activePoint.value !== null
                ? `${formatValue(channel, activePoint.value)} ${meta.unit}`
                : 'Không có số đo hợp lệ'}
            </strong>
            <span className="hx-inspector-tags">
              <span className={'hx-tag' + (activePoint.isOfflineSynced ? ' hx-tag-offline' : '')}>
                {activePoint.isOfflineSynced ? 'Gửi bù offline' : 'Trực tiếp'}
              </span>
              {(activePoint.faultCode !== null || activePoint.value === null) && (
                <span className="hx-tag hx-tag-fault">
                  {activePoint.faultCode
                    ? <>Lỗi: <code className="hx-code">{formatFaultCode(activePoint.faultCode)}</code></>
                    : 'Mẫu không hợp lệ'}
                </span>
              )}
              {activePoint.value !== null && activePoint.faultCode !== null && (
                <span className="hx-inspector-note">Bucket gộp có cả mẫu hợp lệ và mẫu lỗi</span>
              )}
              {activePoint.time < viewFrom && (
                <span className="hx-inspector-note">Bucket biên đầu (bắt đầu trước mốc lọc)</span>
              )}
            </span>
          </>
        ) : status === 'ready' && visiblePoints.length > 0 ? (
          <span className="hx-inspector-hint">
            Di chuột, chạm hoặc nhấn phím ← / → để xem từng điểm. Kéo ngang trên đồ thị để thu phóng (hoặc Ctrl + cuộn).
          </span>
        ) : (
          <span className="hx-inspector-hint">
            Mốc thời gian hiển thị theo múi giờ UTC+7.
          </span>
        )}
      </div>

      {summary.faultCount > 0 && status === 'ready' && (
        <details className="hx-faults">
          <summary>Chi tiết {summary.faultCount} điểm lỗi đầu dò trong khoảng đang xem</summary>
          <ul>
            {shownFaults.map((fault, index) => (
              <li key={`${fault.recordedAt}-${index}`}>
                <time dateTime={fault.recordedAt}>{formatFullUtc7(fault.time)}</time>
                <code className="hx-code">
                  {fault.faultCode ? formatFaultCode(fault.faultCode) : 'INVALID_SAMPLE'}
                </code>
                <span>
                  {fault.value !== null
                    ? `Gộp mẫu (TB ${formatValue(channel, fault.value)} ${meta.unit})`
                    : 'Không vẽ số'}
                  {fault.isOfflineSynced ? ' · Gửi bù offline' : ''}
                  {fault.time < viewFrom ? ' · Bucket biên đầu' : ''}
                </span>
              </li>
            ))}
          </ul>
          {summary.faultCount > shownFaults.length && (
            <p className="hx-fault-cap">
              Hiển thị {shownFaults.length} / {summary.faultCount} điểm lỗi mới nhất trong khoảng đang xem.
            </p>
          )}
        </details>
      )}
    </article>
  );
}
