import type { WidgetCard } from '../../api/generated';
import { channels } from '../pond/telemetry';

export type Card = WidgetCard;
export const labels: Record<string, string> = {
  PH: 'Độ pH', TEMP: 'Nhiệt độ', TDS: 'TDS', LEVEL: 'Mực nước',
  CONNECTION: 'Kết nối', PUMP: 'Máy bơm', AERATOR: 'Sục khí',
};
export const code = (card: Card) => card.targetCode || card.widgetType;
export const title = (card: Card) => labels[code(card)] ?? code(card);

export const keyOf = (c: Card) => c.id ?? code(c);
export const sizes = [
  { label: 'Nhỏ', w: 1, h: 1 },
  { label: 'Rộng', w: 2, h: 1 },
  { label: 'Lớn', w: 2, h: 2 },
];
const order = (a: Card, b: Card) => a.y - b.y || a.x - b.x;
const fits = (c: Card, placed: Card[]) => placed.every(p =>
  c.x >= p.x + p.w || p.x >= c.x + c.w || c.y >= p.y + p.h || p.y >= c.y + c.h);

function vacant(card: Card, placed: Card[], columns: number, start = 0) {
  const slot = { ...card };
  for (let pos = start; ; pos++) {
    slot.x = pos % columns;
    slot.y = Math.floor(pos / columns);
    if (slot.x + slot.w <= columns && fits(slot, placed)) return slot;
  }
}

// Fill gaps with later cards. On mobile export preserve the visible reading order.
export function pack(cards: Card[], columns = 4, ordered = false) {
  const result: Card[] = [];
  let cursor = 0;
  for (const card of cards) {
    const next = vacant(card, result, columns, cursor);
    result.push(next);
    if (ordered) cursor = next.y * columns + next.x + next.w;
  }
  return result.sort(order);
}

export const defaults = pack([...channels, 'CONNECTION', 'PUMP', 'AERATOR'].map(key => ({
  widgetType: key === 'CONNECTION' ? key : ['PUMP','AERATOR'].includes(key) ? 'RELAY' : 'SENSOR',
  targetCode: key, x: 0, y: 0, w: key === 'CONNECTION' ? 2 : 1, h: 1,
})));

export function display(cards: Card[]) {
  if (!cards.length) return defaults;
  const sorted = [...cards].sort(order);
  // Older dashboards use 2/4 widths. Adapt the view without touching the server snapshot.
  const legacy = sorted.some(c => c.w === 4);
  if (sorted.every(c => c.w >= 1 && c.w <= 2 && c.x >= 0 && c.x+c.w <= 4 &&
      c.h >= 1 && (c.h <= 2 || featured(c)) && c.y >= 0 && c.y < 32)) return sorted;
  return pack(sorted.map(c => ({
    ...c, w: (legacy ? c.w > 2 : c.w > 1) ? 2 : 1, h: c.h > 1 ? 2 : 1,
  })));
}

// Keep unrelated tiles in place. Try the vacated cells before finding the next opening.
export function place(cards: Card[], key: string, x: number, y: number, columns: number) {
  const old = cards.find(c => keyOf(c) === key)!;
  const next = { ...old, x: Math.max(0, Math.min(x, columns-old.w)), y: Math.max(0,y) };
  if (old.x === next.x && old.y === next.y) return cards;
  const rest = cards.filter(c => c !== old);
  if (featured(old) || rest.some(c => featured(c) && !fits(c,[next]))) return cards;
  const fixed = [next, ...rest.filter(c => fits(c,[next]))];
  for (const c of rest.filter(c => !fits(c,[next]))) {
    const swap = { ...c, x: old.x, y: old.y };
    fixed.push(swap.x+c.w <= columns && fits(swap,fixed) ? swap : vacant(c,fixed,columns));
  }
  return fixed.sort(order);
}

export function resize(cards: Card[], key: string, size: number, columns: number) {
  const {w,h} = sizes[size];
  const normal = cards.some(c => featured(c) && keyOf(c) === key) ? unpin(cards) : cards;
  return pack(normal.map(c => keyOf(c) === key ? { ...c, w, h } : c),columns);
}

// Use a distinct 2 × 3 footprint for a pin. A regular 2 × 2 tile is always movable.
export const featured = (c: Card) => c.widgetType === 'SENSOR' && c.x === 0 && c.y === 0 && c.w === 2 && c.h === 3;
function unpin(cards: Card[]) {
  return cards.map(c => c.widgetType === 'SENSOR' ? {...c,w:1,h:1} : c);
}

export function pin(cards: Card[], selected: Card, columns: number) {
  if (featured(selected)) return pack(unpin(cards),columns);
  const sides = cards.filter(c => c.widgetType === 'SENSOR' && c !== selected);
  return pack([{ ...selected, w:2, h:3 }, ...sides.map(c => ({ ...c,w:2,h:1 })),
    ...cards.filter(c => c.widgetType !== 'SENSOR')],columns);
}

export function hasSpotlight(cards: Card[], columns: number) {
  return cards.length >= 4 && featured(cards[0]) && cards.slice(1,4).every((c,i) =>
    c.widgetType === 'SENSOR' && c.w === 2 && c.h === 1 &&
    c.x === (columns===2 ? 0 : 2) && c.y === (columns===2 ? 3+i : i));
}

export function equal(a: Card[], b: Card[]) {
  return a.length === b.length && a.every((c, i) => {
    const other = b[i];
    return c.id === other.id && c.widgetType === other.widgetType && c.targetCode === other.targetCode
      && c.x === other.x && c.y === other.y && c.w === other.w && c.h === other.h;
  });
}
