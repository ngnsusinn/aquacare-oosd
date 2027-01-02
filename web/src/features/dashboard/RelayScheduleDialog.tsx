import { useCallback, useEffect, useRef, useState } from 'react';
import type { RelaySchedule } from '../../api/generated';
import { commandKey, describe, getRelaySchedules, saveRelaySchedules, status } from '../access/session';

type Relay = 'PUMP' | 'AERATOR';

type Props = {
  pondId: string;
  relay: Relay;
  bound: boolean;
  close: () => void;
};

const DAY_LABELS: readonly { day: number; short: string; full: string }[] = [
  { day: 1, short: 'T2', full: 'Thứ Hai' },
  { day: 2, short: 'T3', full: 'Thứ Ba' },
  { day: 3, short: 'T4', full: 'Thứ Tư' },
  { day: 4, short: 'T5', full: 'Thứ Năm' },
  { day: 5, short: 'T6', full: 'Thứ Sáu' },
  { day: 6, short: 'T7', full: 'Thứ Bảy' },
  { day: 7, short: 'CN', full: 'Chủ nhật' },
];

const DAY_SECONDS = 86_400;
const WEEK_SECONDS = 7 * DAY_SECONDS;
const MAX_SCHEDULES = 16;

function relayLabel(relay: Relay) {
  return relay === 'PUMP' ? 'Máy bơm' : 'Máy sục khí';
}

function formatDuration(seconds: number) {
  const hrs = Math.floor(seconds / 3600);
  const mins = Math.floor((seconds % 3600) / 60);
  const secs = seconds % 60;
  const parts: string[] = [];
  if (hrs > 0) parts.push(`${hrs} giờ`);
  if (mins > 0) parts.push(`${mins} phút`);
  if (secs > 0 || parts.length === 0) parts.push(`${secs} giây`);
  return parts.join(' ');
}

function formatDays(days: Iterable<number>) {
  const sorted = [...days].sort((a, b) => a - b);
  if (sorted.length === 7) return 'Hàng ngày';
  return sorted.map(d => DAY_LABELS.find(item => item.day === d)?.short ?? String(d)).join(', ');
}

function hasOverlap(schedules: readonly RelaySchedule[]) {
  const intervals: [number, number][] = [];
  for (const item of schedules) {
    const [hh, mm] = item.startTime.split(':').map(Number);
    const offset = hh * 3600 + mm * 60;
    for (const day of item.daysOfWeek) {
      const start = (day - 1) * DAY_SECONDS + offset;
      const end = start + item.durationSeconds;
      if (end <= WEEK_SECONDS) {
        intervals.push([start, end]);
      } else {
        intervals.push([start, WEEK_SECONDS]);
        intervals.push([0, end - WEEK_SECONDS]);
      }
    }
  }
  intervals.sort((a, b) => a[0] - b[0] || a[1] - b[1]);
  for (let i = 1; i < intervals.length; i++) {
    if (intervals[i][0] < intervals[i - 1][1]) return true;
  }
  return false;
}

export default function RelayScheduleDialog({ pondId, relay, bound, close }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const saveKeyRef = useRef<{ signature: string; key: string } | null>(null);

  const [loading, setLoading] = useState(true);
  const [loaded, setLoaded] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [items, setItems] = useState<RelaySchedule[]>([]);

  // Form thêm / sửa một khung lịch
  const [editingIndex, setEditingIndex] = useState<number | null>(null);
  const [startTime, setStartTime] = useState('06:00');
  const [durationSeconds, setDurationSeconds] = useState('600');
  const [daysOfWeek, setDaysOfWeek] = useState<number[]>([1, 2, 3, 4, 5, 6, 7]);

  useEffect(() => {
    const element = dialog.current!;
    element.showModal();
    return () => element.close();
  }, []);

  const load = useCallback(async () => {
    setLoading(true);
    setLoaded(false);
    setError('');
    try {
      const res = await getRelaySchedules(pondId, relay);
      setItems(res.schedules ?? []);
      setLoaded(true);
    } catch (err) {
      setError(await describe(err, 'read'));
      setLoaded(false);
    } finally {
      setLoading(false);
    }
  }, [pondId, relay]);

  useEffect(() => {
    void load();
  }, [load]);

  function resetForm() {
    setEditingIndex(null);
    setStartTime('06:00');
    setDurationSeconds('600');
    setDaysOfWeek([1, 2, 3, 4, 5, 6, 7]);
  }

  function startEdit(index: number) {
    const target = items[index];
    setEditingIndex(index);
    setStartTime(target.startTime);
    setDurationSeconds(String(target.durationSeconds));
    setDaysOfWeek([...target.daysOfWeek]);
    setError('');
    setNotice('');
  }

  function toggleDay(day: number) {
    setDaysOfWeek(prev =>
      prev.includes(day) ? prev.filter(d => d !== day) : [...prev, day].sort((a, b) => a - b),
    );
  }

  function applyDraftEntry(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setError('');
    setNotice('');
    if (!/^([01][0-9]|2[0-3]):[0-5][0-9]$/.test(startTime)) {
      return setError('Giờ bật phải có định dạng HH:mm từ 00:00 đến 23:59.');
    }
    const dur = Number(durationSeconds);
    if (!Number.isInteger(dur) || dur < 1 || dur > DAY_SECONDS) {
      return setError('Thời lượng phải là số nguyên từ 1 đến 86.400 giây (tối đa 24 giờ).');
    }
    if (daysOfWeek.length === 0) {
      return setError('Vui lòng chọn ít nhất một ngày lặp trong tuần.');
    }

    const entry: RelaySchedule = {
      startTime,
      durationSeconds: dur,
      daysOfWeek: new Set([...daysOfWeek].sort((a, b) => a - b)),
    };
    const candidate =
      editingIndex === null
        ? [...items, entry]
        : items.map((item, idx) => (idx === editingIndex ? entry : item));

    if (candidate.length > MAX_SCHEDULES) {
      return setError(`Mỗi rơ-le chỉ hỗ trợ tối đa ${MAX_SCHEDULES} khung giờ hẹn.`);
    }
    if (hasOverlap(candidate)) {
      return setError(
        'Khung giờ này bị chồng lấn với một lịch khác trong tuần (đã tính cả trường hợp chạy qua nửa đêm).',
      );
    }

    setItems(candidate);
    saveKeyRef.current = null;
    resetForm();
  }

  function removeItem(index: number) {
    setItems(prev => prev.filter((_, idx) => idx !== index));
    if (editingIndex === index) resetForm();
    else if (editingIndex !== null && index < editingIndex) setEditingIndex(editingIndex - 1);
    saveKeyRef.current = null;
    setError('');
    setNotice('');
  }

  async function persist(nextSchedules: RelaySchedule[], successMessage: string) {
    if (busy || !bound || !loaded) return;
    if (hasOverlap(nextSchedules)) {
      setError('Các khung giờ hẹn không được chồng nhau.');
      return;
    }
    const signature = JSON.stringify(
      nextSchedules.map(item => ({
        startTime: item.startTime,
        durationSeconds: item.durationSeconds,
        daysOfWeek: [...item.daysOfWeek].sort((a, b) => a - b),
      })),
    );
    const key =
      saveKeyRef.current && saveKeyRef.current.signature === signature
        ? saveKeyRef.current.key
        : commandKey();
    saveKeyRef.current = { signature, key };
    setBusy(true);
    setError('');
    setNotice('');
    try {
      await saveRelaySchedules(pondId, relay, nextSchedules, key);
      saveKeyRef.current = null;
      setItems(nextSchedules);
      resetForm();
      setNotice(successMessage);
    } catch (err) {
      const code = status(err);
      if (code === 409) {
        setError('Ao chưa gắn bo mạch hoặc khóa yêu cầu bị trùng. Hãy kiểm tra và thử lại.');
        saveKeyRef.current = null;
      } else if (code === 422) {
        setError(await describe(err, 'edit'));
        saveKeyRef.current = null;
      } else {
        setError(await describe(err, 'edit'));
      }
    } finally {
      setBusy(false);
    }
  }

  return (
    <dialog
      className="db-dialog db-sched-dialog"
      ref={dialog}
      aria-labelledby="sched-title"
      onCancel={event => {
        event.preventDefault();
        if (!busy) close();
      }}
    >
      <h2 id="sched-title">Lịch hẹn giờ · {relayLabel(relay)}</h2>
      <p>
        Giờ tính theo <strong>giờ Việt Nam (UTC+07:00)</strong>. Lịch được lưu xuống Flash của bo
        để tự chạy kể cả khi mất WiFi. Hỗ trợ lịch qua nửa đêm, tối đa 86.400 giây/khung.
      </p>

      {!bound && (
        <p role="alert">Ao chưa gắn bo mạch. Hãy gắn bo trước khi lưu và đồng bộ lịch xuống bo.</p>
      )}

      {loading ? (
        <p role="status">Đang tải lịch hiện tại…</p>
      ) : !loaded ? (
        <div className="row">
          <button type="button" className="btn btn-primary" disabled={busy} onClick={() => void load()}>
            Thử lại
          </button>
        </div>
      ) : (
        <>
          <div className="db-sched-list">
            <div className="row" style={{ justifyContent: 'space-between' }}>
              <strong>Các khung giờ đã đặt ({items.length})</strong>
              {items.length > 0 && (
                <button
                  type="button"
                  className="btn"
                  disabled={busy || !bound}
                  onClick={() =>
                    void persist(
                      [],
                      `Đã tắt toàn bộ lịch ${relayLabel(relay)} và gửi lệnh đồng bộ xuống bo.`,
                    )
                  }
                >
                  Tắt toàn bộ lịch
                </button>
              )}
            </div>
            {items.length === 0 ? (
              <p className="db-sched-empty">Chưa có khung giờ hẹn nào. Rơ-le chỉ điều khiển tay.</p>
            ) : (
              <ul>
                {items.map((item, idx) => (
                  <li key={`${item.startTime}-${item.durationSeconds}-${[...item.daysOfWeek].join(',')}-${idx}`}>
                    <div>
                      <strong>{item.startTime}</strong> · {formatDuration(item.durationSeconds)}
                      <small>{formatDays(item.daysOfWeek)}</small>
                    </div>
                    <div className="row">
                      <button
                        type="button"
                        className="btn"
                        disabled={busy}
                        onClick={() => startEdit(idx)}
                      >
                        Sửa
                      </button>
                      <button
                        type="button"
                        className="btn"
                        disabled={busy}
                        onClick={() => removeItem(idx)}
                      >
                        Xóa
                      </button>
                    </div>
                  </li>
                ))}
              </ul>
            )}
          </div>

          <form className="db-sched-form" onSubmit={applyDraftEntry}>
            <strong>{editingIndex === null ? 'Thêm khung giờ mới' : 'Chỉnh sửa khung giờ'}</strong>
            <div className="db-sched-fields">
              <label className="field">
                Giờ bật (VN)
                <input
                  type="time"
                  required
                  value={startTime}
                  disabled={busy}
                  onChange={e => setStartTime(e.target.value)}
                />
              </label>
              <label className="field">
                Thời lượng (giây, 1–86400)
                <input
                  type="number"
                  min={1}
                  max={DAY_SECONDS}
                  step={1}
                  required
                  value={durationSeconds}
                  disabled={busy}
                  onChange={e => setDurationSeconds(e.target.value)}
                />
              </label>
            </div>
            <div className="db-sched-days" role="group" aria-label="Ngày lặp trong tuần">
              {DAY_LABELS.map(item => (
                <button
                  key={item.day}
                  type="button"
                  aria-pressed={daysOfWeek.includes(item.day)}
                  title={item.full}
                  disabled={busy}
                  onClick={() => toggleDay(item.day)}
                >
                  {item.short}
                </button>
              ))}
              <button
                type="button"
                disabled={busy}
                onClick={() => setDaysOfWeek([1, 2, 3, 4, 5, 6, 7])}
              >
                Cả tuần
              </button>
            </div>
            <div className="row">
              <button type="submit" className="btn" disabled={busy}>
                {editingIndex === null ? '+ Thêm vào danh sách' : 'Cập nhật khung giờ'}
              </button>
              {editingIndex !== null && (
                <button type="button" className="btn" disabled={busy} onClick={resetForm}>
                  Hủy sửa
                </button>
              )}
            </div>
          </form>
        </>
      )}

      {error && <p role="alert">{error}</p>}
      {notice && <p role="status" className="notice">{notice}</p>}

      <div className="db-actions">
        {busy && <span role="status">Đang đồng bộ…</span>}
        <button type="button" className="btn" disabled={busy} onClick={close}>
          Đóng
        </button>
        <button
          type="button"
          className="btn btn-primary"
          disabled={loading || !loaded || busy || !bound}
          onClick={() =>
            void persist(
              items,
              `Đã lưu ${items.length} khung giờ cho ${relayLabel(relay)} và gửi lệnh đồng bộ xuống bo.`,
            )
          }
        >
          Lưu & đồng bộ bo
        </button>
      </div>
    </dialog>
  );
}
