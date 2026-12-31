import assert from 'node:assert/strict';
import { test, after } from 'node:test';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

// Load the same TypeScript module as the app without starting an HTTP server.
const vite = await createServer({
  root: fileURLToPath(new URL('../', import.meta.url)),
  configFile: false, server: { middlewareMode: true, hmr: false, watch: null },
  optimizeDeps: { noDiscovery: true },
});
after(() => vite.close());
const { display, keyOf, stretch, removeCard, place, resize, projectGrid, pin, featured } =
  await vite.ssrLoadModule('/src/features/dashboard/layout.ts');

const ph = { widgetType: 'SENSOR', targetCode: 'PH', x: 0, y: 0, w: 1, h: 1 };
const second = { ...ph, x: 2, h: 2 };
const load = () => display([ph, second]);
const json = cards => JSON.parse(JSON.stringify(cards));

test('widening the first pH preserves the second through save and reload', () => {
  const cards = load();
  assert.notEqual(keyOf(cards[0]), keyOf(cards[1]));
  const next = stretch(cards, cards[0], 2, 1, 4);
  assert.deepEqual(next.map(keyOf), cards.map(keyOf));
  const saved = json(next);
  assert.deepEqual(saved, [{ ...ph, w: 2 }, second]);
  assert.deepEqual(json(display(saved)), saved);
});

test('remove either pH independently, including after projection to two columns', () => {
  for (const width of [4, 2]) {
    const cards = projectGrid(load(), width);
    for (const i of [0, 1]) {
      const remaining = removeCard(cards, cards[i], width);
      assert.deepEqual(remaining.map(keyOf), [keyOf(cards[1-i])]);
      assert.deepEqual(json(display(json(remaining))), [{ ...(i === 0 ? second : ph), x: 0 }]);
    }
  }
});

test('move, resize and pin follow the selected card after reordering', () => {
  const cards = load();
  const key = keyOf(cards[0]);
  const moved = place(cards, key, 3, 0, 4);
  assert.deepEqual(moved.map(keyOf), [keyOf(cards[1]), key]);
  const resized = resize(moved, key, 2, 4);
  assert.equal(resized.find(c => keyOf(c) === key).w, 2);
  assert.equal(resized.find(c => keyOf(c) !== key).w, 1);
  const pinned = pin(resized, resized.find(c => keyOf(c) === key), 4);
  assert.equal(pinned.length, 2);
  assert.deepEqual(pinned.filter(featured).map(keyOf), [key]);
});

test('a server UUID is preserved alongside two anonymous cards', () => {
  const known = { ...ph, id: '11111111-1111-4111-8111-111111111111', x: 3 };
  const cards = display([known, second, ph]);
  assert.equal(new Set(cards.map(keyOf)).size, 3);
  assert.deepEqual(json(stretch(cards, cards[0], 2, 1, 4)), [{ ...ph, w: 2 }, second, known]);
});
