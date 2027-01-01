import type { SensorChannelConfig, SensorChannel, RelayCommandResponse } from '../../api/generated';

export type Relay = 'PUMP' | 'AERATOR';
type Switch = { on?: boolean; busy?: boolean; error?: string };
export type Controls = { PUMP: Switch; AERATOR: Switch; mask?: number };
export const idle: Controls = { PUMP: {}, AERATOR: {} };
export const bits = { PH: 1, TDS: 2, TEMP: 4, LEVEL: 8 };

export function pending(sensor: SensorChannelConfig, mask?: number) {
  if (sensor.syncStatus !== 'PENDING_SYNC') return false;
  return mask == null || !sensor.channel || Boolean(mask & bits[sensor.channel]) !== sensor.isSamplingEnabled;
}

export function safety(channel: SensorChannel, sensors: SensorChannelConfig[]) {
  const off = (key: SensorChannel) => key === channel ||
    sensors.some(s => s.channel === key && s.isSamplingEnabled === false);
  return off('TEMP') ? off('PH') ? 'NO_TEMP_NO_PH' : 'NO_TEMP' : off('PH') ? 'NO_PH' : 'FULL';
}

type Frame = Record<string, unknown>;
type Flight = { id?: string; early: Map<string, Frame>; timer?: ReturnType<typeof setTimeout> };
const normalize = (value: unknown) => typeof value === 'string' ? value.replace(/:/g,'').toUpperCase() : '';

// One tracker per live pond binding, shared by duplicate cards and retained across renders.
export function controller(pondId: string, mac: string, publish: (value: Controls) => void,
  send: (relay: Relay, on: boolean) => Promise<RelayCommandResponse>, failure: (e: unknown) => string) {
  let value = idle;
  let online = false;
  const flights = new Map<Relay, Flight>();
  const stamp = { PUMP: -Infinity, AERATOR: -Infinity };

  function update(relay: Relay, state: Switch) {
    value = { ...value, [relay]: state };
    publish(value);
  }
  function finish(relay: Relay, error?: string, on = value[relay].on) {
    clearTimeout(flights.get(relay)?.timer);
    flights.delete(relay);
    update(relay, { on, error });
  }
  function result(relay: Relay, data: Frame) {
    const job = flights.get(relay);
    const id = data.commandId;
    if (typeof id !== 'string' || !id || data.status === 'PENDING') return;
    // A fast board can acknowledge before fetch resolves with the command id.
    if (job && !job.id) {
      if (job.early.size < 32) job.early.set(id, data);
      return;
    }
    if (job && job.id !== id) return;
    const time = Date.parse(String(data.updatedAt));
    if (data.status === 'APPLIED' || data.status === 'DUPLICATE') {
      if (typeof data.confirmedOn !== 'boolean') return;
      if (time < stamp[relay]) return;
      if (Number.isFinite(time)) stamp[relay] = time;
      finish(relay, undefined, data.confirmedOn);
    } else if (job && data.status === 'TIMEOUT') {
      clearTimeout(job.timer);
      update(relay, { on: value[relay].on, error: 'Không phản hồi' });
    } else if (job && (data.status === 'REJECTED_LOCAL' || data.status === 'SUPERSEDED')) {
      finish(relay, data.status === 'SUPERSEDED' ? 'Lệnh đã được thay thế' : 'Bo từ chối lệnh. Kiểm tra thiết bị.');
    }
  }

  function receive(data: Frame) {
    if (!mac || data.pondId !== pondId || normalize(data.deviceMac) !== normalize(mac)) return;
    if (data.type === 'device_status') {
      online = data.online === true && data.status === 'ONLINE';
      const time = Date.parse(String(data.updatedAt));
      for (const relay of ['PUMP','AERATOR'] as const) {
        // A status broadcast must not complete an in-flight command.
        if (value[relay].busy || time < stamp[relay]) continue;
        const states = data.relays as Frame | undefined;
        const on = states?.[relay] ?? (typeof data.relayBitmap === 'number'
          ? Boolean(data.relayBitmap & (relay === 'PUMP' ? 1 : 2)) : undefined);
        if (typeof on !== 'boolean') continue;
        if (Number.isFinite(time)) stamp[relay] = time;
        if (on !== value[relay].on) finish(relay, undefined, on);
      }
    } else if (data.type === 'command_result' && data.cmd === 'RELAY') {
      if (data.relay === 'PUMP' || data.relay === 'AERATOR') result(data.relay, data);
      return;
    } else if (data.type !== 'command_result' || data.cmd !== 'SET_MASK' ||
      (data.status !== 'APPLIED' && data.status !== 'DUPLICATE')) return;
    const mask = data.activeAdcMask;
    if (typeof mask === 'number' && Number.isInteger(mask) && mask >= 0 && mask <= 15 &&
        data.maskSyncStatus === 'SYNCED' && mask === data.desiredAdcMask && mask !== value.mask) {
      value = { ...value, mask };
      publish(value);
    }
  }

  async function toggle(relay: Relay) {
    const { busy, on } = value[relay];
    if (!online || busy || on === undefined) return;
    const job: Flight = { early: new Map() };
    flights.set(relay, job);
    update(relay, { on, busy: true });
    try {
      const reply = await send(relay, !on);
      if (flights.get(relay) !== job) return;
      if (!reply.commandId || reply.pondId !== pondId || normalize(reply.deviceMac) !== normalize(mac)
          || reply.relay !== relay || reply.desiredOn !== !on) {
        finish(relay, 'Lệnh không khớp. Tải lại ao.');
        return;
      }
      job.id = reply.commandId;
      const early = job.early.get(job.id);
      job.early.clear();
      // Use the server interval rather than assuming synchronized browser and server clocks.
      const duration = reply.timeoutAt.getTime() - reply.requestedAt.getTime();
      job.timer = setTimeout(() => {
        if (flights.get(relay) === job) update(relay, { on, error: 'Không phản hồi' });
      }, duration > 0 ? Math.min(3000, duration) : 3000);
      if (early) result(relay, early);
    } catch (error) {
      if (flights.get(relay) === job) finish(relay, failure(error));
    }
  }
  function close() {
    online = false;
    flights.forEach(job => clearTimeout(job.timer));
    flights.clear();
  }
  return { receive, toggle, close };
}
