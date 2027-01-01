import type { SensorChannelConfig, SensorChannel, RelayCommandResponse } from '../../api/generated';

export type Relay = 'PUMP' | 'AERATOR';
type Switch = { on?: boolean; busy?: boolean; error?: string };
export type Controls = { PUMP: Switch; AERATOR: Switch; mask?: number; maskRevision?: number; invalidBits?: number };
export const idle: Controls = { PUMP: {}, AERATOR: {} };
export const bits = { PH: 1, TDS: 2, TEMP: 4, LEVEL: 8 };

export function pending(sensor: SensorChannelConfig, controls: Controls, after = 0) {
  if (sensor.syncStatus !== 'PENDING_SYNC') return false;
  const { mask, maskRevision } = controls;
  if (!maskRevision || maskRevision <= after) return true;
  if (mask == null || !sensor.channel) return true;
  const bit = bits[sensor.channel];
  return Boolean((controls.invalidBits ?? 0) & bit) || Boolean(mask & bit) !== sensor.isSamplingEnabled;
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
  const confirmedAt = { PUMP: -Infinity, AERATOR: -Infinity };
  let maskStamp = -Infinity;
  let revision = 0;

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
    const applied = data.status === 'APPLIED' || data.status === 'DUPLICATE';
    if (applied && typeof data.confirmedOn !== 'boolean') return;
    // A fast board can acknowledge before fetch resolves with the command id.
    if (job && !job.id) {
      const previous = job.early.get(id);
      if (previous?.status === 'APPLIED' || previous?.status === 'DUPLICATE') return;
      if (previous || job.early.size < 32) job.early.set(id, data);
      return;
    }
    // A local request owns this relay until resolved, including late ACKs after timeout.
    if (job && job.id !== id) return;
    if (applied && typeof data.confirmedOn === 'boolean') {
      const time = Date.parse(String(data.updatedAt));
      // Other tabs share the board. Only a fresh confirmed result may replace our snapshot.
      if (!job && (!Number.isFinite(time) || time <= confirmedAt[relay])) return;
      if (Number.isFinite(time)) confirmedAt[relay] = Math.max(confirmedAt[relay], time);
      finish(relay, undefined, data.confirmedOn);
      return;
    }
    if (!job) return;
    if (data.status === 'TIMEOUT') {
      clearTimeout(job.timer);
      update(relay, { on: value[relay].on, error: 'Không phản hồi' });
    } else if (data.status === 'REJECTED_LOCAL' || data.status === 'SUPERSEDED') {
      finish(relay, data.status === 'SUPERSEDED' ? 'Lệnh đã được thay thế' : 'Bo từ chối lệnh. Kiểm tra thiết bị.');
    }
  }

  function receive(data: Frame) {
    if (!mac || data.pondId !== pondId || normalize(data.deviceMac) !== normalize(mac)) return;
    if (data.type === 'device_status') {
      online = data.online === true && data.status === 'ONLINE';
      for (const relay of ['PUMP','AERATOR'] as const) {
        // Bootstrap only. Even after timeout, only a matching ACK confirms a local command.
        if (value[relay].on !== undefined || flights.has(relay)) continue;
        const states = data.relays as Frame | undefined;
        const on = states?.[relay] ?? (typeof data.relayBitmap === 'number'
          ? Boolean(data.relayBitmap & (relay === 'PUMP' ? 1 : 2)) : undefined);
        if (typeof on !== 'boolean') continue;
        const time = Date.parse(String(data.updatedAt));
        if (Number.isFinite(time)) confirmedAt[relay] = time;
        update(relay, { on });
      }
    } else if (data.type === 'command_result' && data.cmd === 'RELAY') {
      if (data.relay === 'PUMP' || data.relay === 'AERATOR') result(data.relay, data);
      return;
    } else if (data.type !== 'command_result' || data.cmd !== 'SET_MASK') return;

    const time = Date.parse(String(data.updatedAt));
    if (time < maskStamp) return;
    if (data.maskSyncStatus === 'PENDING_SYNC') {
      if (Number.isFinite(time)) maskStamp = time;
      // Invalidate changed channels without undoing a prior sync on unrelated ones.
      const active = data.activeAdcMask;
      const desired = data.desiredAdcMask;
      const changed = typeof active === 'number' && typeof desired === 'number' && value.mask != null
        ? (active ^ desired) | (active ^ value.mask) : 15;
      const invalidBits = (value.invalidBits ?? 0) | changed;
      if (invalidBits !== value.invalidBits) {
        value = { ...value, invalidBits };
        publish(value);
      }
      return;
    }
    if (data.type === 'device_status' ? !online :
      data.status !== 'APPLIED' && data.status !== 'DUPLICATE') return;
    const mask = data.activeAdcMask;
    if (typeof mask !== 'number' || !Number.isInteger(mask) || mask < 0 || mask > 15 ||
        data.maskSyncStatus !== 'SYNCED' || mask !== data.desiredAdcMask) return;
    if (time === maskStamp && data.type === 'device_status') return;
    if (Number.isFinite(time)) maskStamp = time;
    value = { ...value, mask, maskRevision: ++revision, invalidBits: 0 };
    publish(value);
  }

  async function toggle(relay: Relay) {
    const { busy, on } = value[relay];
    if (!online || busy || on === undefined) return;
    const job: Flight = { early: new Map() };
    flights.set(relay, job);
    // The HTTP round trip counts towards the same three-second deadline.
    job.timer = setTimeout(() => {
      if (flights.get(relay) === job) update(relay, { on, error: 'Không phản hồi' });
    }, 3000);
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
