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

// Compact only on explicit actions or when projecting a wider layout onto a phone.
export function pack(cards: Card[], columns = 4) {
  const result: Card[] = [];
  for (const card of cards) result.push(vacant(card, result, columns));
  return result.sort(order);
}

export const defaults = pack([...channels, 'CONNECTION', 'PUMP', 'AERATOR'].map(key => ({
  widgetType: key === 'CONNECTION' ? key : ['PUMP','AERATOR'].includes(key) ? 'RELAY' : 'SENSOR',
  targetCode: key, x: 0, y: 0, w: key === 'CONNECTION' ? 2 : 1, h: 1,
})));

export function display(cards: Card[]) {
  return cards.length ? [...cards].sort(order) : defaults;
}

export function extent(cards: Card[]) {
  return Math.max(...cards.map(c => c.x + c.w));
}

// A mobile drop already has exact coordinates, including intentional gaps.
// Do not repack it on render, on save or after reloading.
export function projectGrid(cards: Card[], columns: number) {
  const width = extent(cards);
  if (width <= columns) return cards;
  return pack(cards.map(c => ({
    ...c, w: width <= 4 ? Math.min(columns, c.w) : Math.max(1, Math.round(c.w * columns / width)),
  })), columns);
}

// Keep unrelated tiles in place. Try the vacated cells before finding the next opening.
export function place(cards: Card[], key: string, x: number, y: number, columns: number) {
  const old = cards.find(c => keyOf(c) === key)!;
  const next = { ...old, x: Math.max(0, Math.min(x, columns-old.w)), y: Math.max(0,y) };
  if (old.x === next.x && old.y === next.y) return cards;
  return relocate(cards, old, next, columns);
}

export function stretch(cards: Card[], old: Card, w: number, h: number, columns: number) {
  const next = { ...old, w: Math.max(1, Math.min(w, columns - old.x)), h: Math.max(1, h) };
  if (next.w === old.w && next.h === old.h) return cards;
  // The top-left 2×3 sensor footprint is reserved for explicit pinning.
  if (featured(next)) return cards;
  return relocate(cards, old, next, columns);
}

function relocate(cards: Card[], old: Card, next: Card, columns: number) {
  const rest = cards.filter(c => keyOf(c) !== keyOf(old));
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
