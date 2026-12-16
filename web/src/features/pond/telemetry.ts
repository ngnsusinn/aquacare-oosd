export type Reading = {
  recordedAt: string;
  ph: number | null;
};

function isObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

// Provisional WS projection of TelemetryIngested until OOP-7 publishes the wire format.
// Unrelated frames (auth, heartbeat, other sensors) must not overwrite a reading.
export function readPh(raw: unknown, pondId: string): Reading | null {
  if (typeof raw !== 'string') return null;
  let frame: unknown;
  try {
    frame = JSON.parse(raw);
  } catch {
    return null;
  }
  if (!isObject(frame) || frame.pondId !== pondId || frame.isOfflineSynced === true) return null;
  const { readings, recordedAt, faults } = frame;
  if (typeof recordedAt !== 'string' || !Number.isFinite(Date.parse(recordedAt))) return null;
  const fault = isObject(faults) && Boolean(faults.PH);
  if (!fault && (!isObject(readings) || !('PH' in readings))) return null;

  const value = isObject(readings) ? readings.PH : null;
  const valid = !fault && typeof value === 'number' && Number.isFinite(value)
    && value >= 0 && value <= 14;
  return { recordedAt, ph: valid ? value : null };
}
