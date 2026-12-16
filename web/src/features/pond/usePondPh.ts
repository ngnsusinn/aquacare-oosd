import { useEffect, useState } from 'react';
import { buildWebSocketUrl } from '../../api/gateway';
import { readPh, type Reading } from './telemetry';

type Connection = 'connecting' | 'online' | 'lost' | 'denied';
type State = { connection: Connection; sample: Reading | null; lastMeasuredAt: string | null };
const initial: State = { connection: 'connecting', sample: null, lastMeasuredAt: null };
// Sprint 1 mock emits every second. Confirm the live cadence with OOP-7.
const SILENCE_MS = 4500;

export function usePondPh(pondId: string, token: string) {
  const [state, setState] = useState<State>(initial);

  useEffect(() => {
    setState(initial);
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

    function disconnect(denied = false) {
      detach();
      if (disposed) return;
      // Never display a stale value as live. Keep only the last valid measurement time.
      setState(previous => ({
        connection: denied ? 'denied' : 'lost',
        sample: null,
        lastMeasuredAt: denied ? null : previous.lastMeasuredAt,
      }));
      if (!denied) {
        retry = window.setTimeout(connect, delay);
        delay = Math.min(4000, delay * 2);
      }
    }

    function armWatchdog() {
      window.clearTimeout(watchdog);
      watchdog = window.setTimeout(() => disconnect(), SILENCE_MS);
    }

    function connect() {
      if (disposed) return;
      try {
        socket = new WebSocket(url);
      } catch {
        disconnect();
        return;
      }
      armWatchdog();
      const current = socket;
      current.onopen = () => {
        current.send(JSON.stringify({ type: 'auth', token }));
      };
      current.onclose = event => disconnect([1008, 4401, 4403].includes(event.code));
      current.onerror = () => disconnect();
      current.onmessage = event => {
        const sample = readPh(event.data, pondId);
        if (!sample || Date.parse(sample.recordedAt) < latest) return;
        latest = Date.parse(sample.recordedAt);
        armWatchdog();
        delay = 500;
        setState(previous => ({
          connection: 'online',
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
  }, [pondId, token]);

  return state;
}
