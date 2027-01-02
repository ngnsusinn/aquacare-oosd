import { useCallback, useEffect, useRef, useState } from 'react';
import type { SensorChannelConfig } from '../../api/generated';
import { types, type Pond } from '../access/model';
import { dashboardDetails, fetchTelemetryHistory, status as httpStatus } from '../access/session';
import type { Channel } from '../pond/telemetry';
import { clampZoomWindow } from './chartMath';
import {
  CHANNEL_META,
  HISTORY_CHANNELS,
  RANGES,
  describeHistoryError,
  formatRangeUtc7,
  normalizePoints,
  rangeBounds,
  type HistoryPoint,
  type HistoryRange,
} from './model';
import TelemetryChart from './TelemetryChart';
import './history.css';

type ChannelState = {
  status: 'loading' | 'ready' | 'error';
  points: HistoryPoint[];
  error: string;
  httpStatus: number;
};

const loadingState: ChannelState = { status: 'loading', points: [], error: '', httpStatus: 0 };

function initialChannelStates(): Record<Channel, ChannelState> {
  return {
    PH: loadingState,
    TDS: loadingState,
    TEMP: loadingState,
    LEVEL: loadingState,
  };
}

type RequestWindow = {
  from: number;
  to: number;
  custom: boolean;
};

type Props = {
  summary: Pond;
  onOpenDashboard: () => void;
};

export default function HistoryView({ summary, onOpenDashboard }: Props) {
  const [range, setRange] = useState<HistoryRange>('24h');
  const [filter, setFilter] = useState<'ALL' | Channel>('ALL');
  const [requestWindow, setRequestWindow] = useState<RequestWindow>(() => {
    const { from, to } = rangeBounds('24h');
    return { from: from.getTime(), to: to.getTime(), custom: false };
  });
  const [zoomWindow, setZoomWindow] = useState<[number, number] | null>(null);
  const [sensors, setSensors] = useState<SensorChannelConfig[] | undefined>(summary.sensors);
  const [channelsState, setChannelsState] = useState<Record<Channel, ChannelState>>(initialChannelStates);
  const [reloadTick, setReloadTick] = useState(0);
  const controllerRef = useRef<AbortController | null>(null);

  useEffect(() => {
    setSensors(summary.sensors);
  }, [summary.id, summary.sensors]);

  const loadChannel = useCallback((
    channel: Channel,
    from: Date,
    to: Date,
    controller: AbortController,
  ) => {
    fetchTelemetryHistory(summary.id, channel, from, to, controller.signal)
      .then(raw => {
        if (controller.signal.aborted) return;
        const points = normalizePoints(raw);
        setChannelsState(prev => ({
          ...prev,
          [channel]: { status: 'ready', points, error: '', httpStatus: 200 },
        }));
      })
      .catch(async error => {
        if (controller.signal.aborted) return;
        const message = await describeHistoryError(error);
        if (controller.signal.aborted) return;
        setChannelsState(prev => ({
          ...prev,
          [channel]: { status: 'error', points: [], error: message, httpStatus: httpStatus(error) },
        }));
      });
  }, [summary.id]);

  useEffect(() => {
    const controller = new AbortController();
    controllerRef.current = controller;
    setChannelsState(initialChannelStates());
    const from = new Date(requestWindow.from);
    const to = new Date(requestWindow.to);

    dashboardDetails(summary.id)
      .then(detail => {
        if (!controller.signal.aborted && detail.id === summary.id && Array.isArray(detail.sensors)) {
          setSensors(detail.sensors);
        }
      })
      .catch(() => { /* Giữ cấu hình cảm biến hiện có từ danh sách ao. */ });

    for (const channel of HISTORY_CHANNELS) {
      loadChannel(channel, from, to, controller);
    }

    return () => {
      controller.abort();
      if (controllerRef.current === controller) controllerRef.current = null;
    };
  }, [summary.id, requestWindow.from, requestWindow.to, reloadTick, loadChannel]);

  function retryChannel(channel: Channel) {
    const controller = controllerRef.current;
    if (!controller || controller.signal.aborted) {
      setReloadTick(n => n + 1);
      return;
    }
    setChannelsState(prev => ({ ...prev, [channel]: loadingState }));
    loadChannel(channel, new Date(requestWindow.from), new Date(requestWindow.to), controller);
  }

  function selectRange(next: HistoryRange) {
    const { from, to } = rangeBounds(next);
    setRange(next);
    setZoomWindow(null);
    setRequestWindow({ from: from.getTime(), to: to.getTime(), custom: false });
  }

  function refresh() {
    if (requestWindow.custom) {
      setReloadTick(n => n + 1);
      return;
    }
    const { from, to } = rangeBounds(range);
    setZoomWindow(null);
    setRequestWindow({ from: from.getTime(), to: to.getTime(), custom: false });
  }

  const activeFrom = zoomWindow ? zoomWindow[0] : requestWindow.from;
  const activeTo = zoomWindow ? zoomWindow[1] : requestWindow.to;
  const activeSpan = activeTo - activeFrom;
  const isZoomed = zoomWindow !== null && (zoomWindow[0] > requestWindow.from || zoomWindow[1] < requestWindow.to);
  const rangeOption = RANGES.find(item => item.id === range) ?? RANGES[1];

  function applyZoom(from: number, to: number) {
    const [nextFrom, nextTo] = clampZoomWindow(from, to, requestWindow.from, requestWindow.to);
    if (nextFrom <= requestWindow.from && nextTo >= requestWindow.to) setZoomWindow(null);
    else setZoomWindow([nextFrom, nextTo]);
  }

  function zoomBy(factor: number) {
    const center = (activeFrom + activeTo) / 2;
    const nextSpan = activeSpan * factor;
    applyZoom(center - nextSpan / 2, center + nextSpan / 2);
  }

  function panBy(fraction: number) {
    const shift = activeSpan * fraction;
    let nextFrom = activeFrom + shift;
    let nextTo = activeTo + shift;
    if (nextFrom < requestWindow.from) {
      nextFrom = requestWindow.from;
      nextTo = nextFrom + activeSpan;
    } else if (nextTo > requestWindow.to) {
      nextTo = requestWindow.to;
      nextFrom = nextTo - activeSpan;
    }
    applyZoom(nextFrom, nextTo);
  }

  function loadZoomedDetail() {
    if (!isZoomed) return;
    setZoomWindow(null);
    setRequestWindow({ from: activeFrom, to: activeTo, custom: true });
  }

  const visibleChannels = filter === 'ALL' ? HISTORY_CHANNELS : [filter];
  const statesList = HISTORY_CHANNELS.map(ch => channelsState[ch]);
  const allReady = statesList.every(item => item.status === 'ready');
  const allEmpty = allReady && statesList.every(item => item.points.length === 0);
  const allForbidden = statesList.every(item => item.status === 'error' && item.httpStatus === 403);
  const anyLoading = statesList.some(item => item.status === 'loading');

  return (
    <section className="hx" aria-label="Biểu đồ lịch sử 4 chỉ số">
      <div className="hx-bar">
        <div className="hx-heading">
          <h1>Lịch sử: {summary.pondName}</h1>
          <p>{types[summary.pondType]} · {summary.deviceMac ? `Bo ${summary.deviceMac}` : 'Chưa gắn bo'}</p>
        </div>
        <div className="hx-bar-actions">
          <button type="button" className="btn" onClick={onOpenDashboard}>
            ← Bảng điều khiển
          </button>
          <button type="button" className="btn btn-primary" disabled={anyLoading} onClick={refresh}>
            {anyLoading ? 'Đang tải…' : 'Làm mới'}
          </button>
        </div>
      </div>

      <div className="hx-controls" role="region" aria-label="Bộ lọc thời gian và thu phóng">
        <div className="hx-group" role="group" aria-label="Khoảng thời gian">
          {RANGES.map(item => (
            <button
              key={item.id}
              type="button"
              className="hx-chip"
              aria-pressed={!requestWindow.custom && range === item.id}
              onClick={() => selectRange(item.id)}
            >
              {item.label}
            </button>
          ))}
        </div>

        <div className="hx-group" role="group" aria-label="Chọn chỉ số">
          <button
            type="button"
            className="hx-chip"
            aria-pressed={filter === 'ALL'}
            onClick={() => setFilter('ALL')}
          >
            Tất cả (4)
          </button>
          {HISTORY_CHANNELS.map(channel => (
            <button
              key={channel}
              type="button"
              className="hx-chip"
              aria-pressed={filter === channel}
              onClick={() => setFilter(channel)}
            >
              {CHANNEL_META[channel].label}
            </button>
          ))}
        </div>

        <div className="hx-group hx-zoom-bar" role="group" aria-label="Điều khiển thu phóng">
          <button type="button" className="hx-icon-btn" aria-label="Phóng to" title="Phóng to"
            disabled={activeSpan <= 10_000} onClick={() => zoomBy(0.5)}>+</button>
          <button type="button" className="hx-icon-btn" aria-label="Thu nhỏ" title="Thu nhỏ"
            disabled={!isZoomed} onClick={() => zoomBy(2)}>−</button>
          <button type="button" className="hx-icon-btn" aria-label="Dịch về trước" title="Dịch về trước"
            disabled={!isZoomed || activeFrom <= requestWindow.from} onClick={() => panBy(-0.25)}>←</button>
          <button type="button" className="hx-icon-btn" aria-label="Dịch về sau" title="Dịch về sau"
            disabled={!isZoomed || activeTo >= requestWindow.to} onClick={() => panBy(0.25)}>→</button>
          <button type="button" className="hx-chip" disabled={!isZoomed} onClick={() => setZoomWindow(null)}>
            Đặt lại thu phóng
          </button>
          {isZoomed && (
            <button type="button" className="hx-chip" onClick={loadZoomedDetail}>
              Tải chi tiết khoảng này
            </button>
          )}
          {requestWindow.custom && (
            <button type="button" className="hx-chip" onClick={() => selectRange(range)}>
              Về {rangeOption.label}
            </button>
          )}
        </div>
      </div>

      <div className="hx-meta">
        <p className="hx-window">
          <strong>Đang hiển thị:</strong> {formatRangeUtc7(activeFrom, activeTo)}
          {isZoomed && <span> · (đang thu phóng trong {formatRangeUtc7(requestWindow.from, requestWindow.to)})</span>}
          {!requestWindow.custom && <span> · {rangeOption.bucketNote}</span>}
        </p>

        <ul className="hx-legend" aria-label="Chú giải ký hiệu biểu đồ">
          <li>
            <svg width="26" height="14" viewBox="0 0 26 14" aria-hidden="true">
              <line x1="2" y1="7" x2="24" y2="7" stroke="var(--navy)" strokeWidth="2"/>
              <circle cx="13" cy="7" r="3" fill="var(--navy)"/>
            </svg>
            Trực tiếp
          </li>
          <li>
            <svg width="26" height="14" viewBox="0 0 26 14" aria-hidden="true">
              <rect x="0" y="0" width="26" height="14" fill="rgba(11, 43, 92, 0.12)"/>
              <line x1="1" y1="7" x2="25" y2="7" stroke="var(--navy)" strokeWidth="2" strokeDasharray="4 3"/>
              <rect x="10" y="4" width="6" height="6" fill="#fff" stroke="var(--navy)" strokeWidth="1.6"/>
            </svg>
            Gửi bù offline
          </li>
          <li>
            <svg width="22" height="14" viewBox="0 0 22 14" aria-hidden="true">
              <path d="M11 2 L17 12 L5 12 Z" fill="var(--navy)"/>
            </svg>
            Lỗi đầu dò (không vẽ số)
          </li>
          <li>
            <svg width="26" height="14" viewBox="0 0 26 14" aria-hidden="true">
              <line x1="2" y1="7" x2="24" y2="7" stroke="var(--navy)" strokeWidth="1.5" strokeDasharray="2 3"/>
            </svg>
            Ngưỡng cảnh báo
          </li>
        </ul>
      </div>

      {allForbidden ? (
        <div className="alert" role="alert">
          Không có quyền xem lịch sử ao này hoặc ao không tồn tại.
          <button type="button" className="btn" onClick={refresh}>Thử lại</button>
        </div>
      ) : (
        <>
          {allEmpty && (
            <p className="notice" role="status">
              Ao chưa có dữ liệu đo trong khoảng thời gian đã chọn.
              {!summary.deviceMac ? ' Ao hiện chưa gắn bo điều khiển.' : ''}
            </p>
          )}
          <div className={'hx-grid' + (filter === 'ALL' ? '' : ' hx-grid-single')}>
            {visibleChannels.map(channel => {
              const state = channelsState[channel];
              return (
                <TelemetryChart
                  key={channel}
                  channel={channel}
                  status={state.status}
                  points={state.points}
                  error={state.error}
                  sensor={sensors?.find(item => item.channel === channel)}
                  hasMac={Boolean(summary.deviceMac)}
                  fullFrom={requestWindow.from}
                  fullTo={requestWindow.to}
                  viewFrom={activeFrom}
                  viewTo={activeTo}
                  isZoomed={isZoomed}
                  onZoom={applyZoom}
                  onRetry={() => retryChannel(channel)}
                />
              );
            })}
          </div>
        </>
      )}
    </section>
  );
}
