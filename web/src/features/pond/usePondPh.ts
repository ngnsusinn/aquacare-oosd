import { useCallback, useSyncExternalStore } from 'react';
import { buildWebSocketUrl } from '../../api/gateway';
import { readPh, type Reading } from './telemetry';

type Connection = 'connecting' | 'waiting' | 'online' | 'stale' | 'lost' | 'denied' | 'badPond';
type State = { online?: boolean; connection: Connection; sample: Reading | null; lastMeasuredAt: string | null };
const initial: State = { connection: 'connecting', sample: null, lastMeasuredAt: null };
const mock = import.meta.env.DEV && import.meta.env.MODE === 'mock';
const OPEN_TIMEOUT_MS = 4500;
// OOP-6 publishes every 5s by default. OOP-7 has no application heartbeat or auth ACK.
const PH_TIMEOUT_MS = mock ? 4500 : 12000;

export function readStatus(raw: unknown, pondId: string, mac?: string) {
  if (typeof raw !== 'string') return;
  try {
    const data = JSON.parse(raw);
    if (data?.type !== 'device_status' || data.pondId !== pondId) return;
    if (data.status === 'UNBOUND') return 'UNBOUND';
    if (!mac || data.deviceMac !== mac) return;
    if (data.status === 'ONLINE' && data.online === true) return 'ONLINE';
    if (data.status === 'OFFLINE' && data.online === false) return 'OFFLINE';
  } catch { return; }
}

type Stream = { value: State; listeners: Set<() => void>; close: () => void };
const streams = new Map<string, Stream>();
// The list badge and the pH card share one authenticated connection per bound pond.
export function subscribePond(pondId: string, token: string, mac: string | undefined, notify: () => void) {
  const key = JSON.stringify([pondId, token, mac]);
  let stream = streams.get(key);
  if (!stream) {
    const entry: Stream = { value: initial, listeners: new Set(), close: () => {} };
    streams.set(key, entry);
    entry.close = connectPond(pondId, token, mac, update => {
      entry.value = typeof update === 'function' ? update(entry.value) : update;
      entry.listeners.forEach(fn => fn());
    });
    stream = entry;
  }
  const active = stream;
  active.listeners.add(notify);
  return () => {
    active.listeners.delete(notify);
    if (!active.listeners.size) {
      active.close();
      streams.delete(key);
    }
  };
}
function useStream<T>(pondId: string, token: string, mac: string | undefined, select: (s: State) => T) {
  const subscribe = useCallback((notify: () => void) => subscribePond(pondId, token, mac, notify), [pondId, token, mac]);
  return useSyncExternalStore(subscribe, () => select(streams.get(JSON.stringify([pondId, token, mac]))?.value ?? initial));
}
export function useDeviceStatus(pondId: string, token: string, mac: string) {
  return useStream(pondId, token, mac, s => s.online);
}
export function usePondPh(pondId: string, token: string, mac?: string) {
  return useStream(pondId, token, mac, s => s);
}
function connectPond(pondId: string, token: string, mac: string | undefined,
  setState: (value: State | ((previous: State) => State)) => void) {
  const url = buildWebSocketUrl('/ws/v1/ponds/' + encodeURIComponent(pondId) + '/live');
  let socket: WebSocket | undefined;
  let watchdog: number;
  let retry: number;
  let delay = 500;
  let disposed = false;
  let latest = -Infinity;

  function detach() {
    window.clearTimeout(watchdog);
    if (!socket) return;
    socket.onopen = socket.onclose = socket.onerror = socket.onmessage = null;
    socket.close();
    socket = undefined;
  }

  function disconnect(code?: number) {
    detach();
    if (disposed) return;
    if (code === 1007 || (code && [1008, 4401, 4403].includes(code))) {
      setState({ ...initial, connection: code === 1007 ? 'badPond' : 'denied' });
      return;
    }
    setState(previous => ({ ...previous, connection: 'lost', sample: null, online: undefined }));
    retry = window.setTimeout(connect, delay);
    delay = Math.min(4000, delay * 2);
  }

  function waitForPh() {
    window.clearTimeout(watchdog);
    watchdog = window.setTimeout(() => {
      // In the 1 Hz mock, "silent" explicitly simulates a broken transport.
      if (mock) return disconnect();
      // Real frames can contain other sensors only. Do not tear down a healthy socket.
      setState(previous => ({ ...previous, connection: 'stale', sample: null }));
    }, PH_TIMEOUT_MS);
  }

  function connect() {
    if (disposed) return;
    try {
      socket = new WebSocket(url);
    } catch {
      disconnect();
      return;
    }
    const current = socket;
    watchdog = window.setTimeout(() => disconnect(), OPEN_TIMEOUT_MS);
    current.onopen = () => {
      current.send(JSON.stringify({ type: 'auth', token }));
      setState(previous => ({ ...previous, connection: 'waiting', sample: null }));
      waitForPh();
    };
    current.onclose = event => disconnect(event.code);
    current.onerror = () => disconnect();
    current.onmessage = event => {
      const status = readStatus(event.data, pondId, mac);
      if (status) {
        delay = 500;
        const online = status === 'UNBOUND' ? undefined : status === 'ONLINE';
        setState(previous => ({ ...previous, online,
          sample: online ? previous.sample : null,
          connection: online ? previous.connection : 'waiting' }));
        return;
      }
      const sample = readPh(event.data, pondId, mac);
      if (!sample) return;
      const time = Date.parse(sample.recordedAt);
      if (time < latest) return;
      latest = time;
      waitForPh();
      delay = 500;
      setState(previous => ({
        ...previous, connection: 'online',
        sample,
        lastMeasuredAt: sample.ph === null ? previous.lastMeasuredAt : sample.recordedAt,
      }));
    };
  }

  // StrictMode mounts twice in development. Only open a socket for a retained effect.
  retry = window.setTimeout(connect, 0);
  return () => {
    disposed = true;
    window.clearTimeout(retry);
    detach();
  };
}
