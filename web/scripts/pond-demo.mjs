// Development-only stand-in for the Kong endpoint. No real credentials.
import { createInterface } from 'node:readline';
import { once } from 'node:events';
import { createServer } from 'vite';
import { WebSocketServer, WebSocket } from 'ws';

const gateway = new WebSocketServer({ host: '127.0.0.1', port: 0, maxPayload: 2048 });
await once(gateway, 'listening');
process.env.VITE_KONG_BASE_URL = 'http://127.0.0.1:' + gateway.address().port;
const app = await createServer({ mode: 'mock', server: { host: '127.0.0.1' } });
await app.listen();
const origin = new URL(app.resolvedUrls.local[0]).origin;
const pondId = '00000000-0000-4000-8000-000000000001';
const clients = new Set();
let value = 7.42;
let auto = true;
let mode = 'on';

function publish() {
  if (mode !== 'on') return;
  const frame = JSON.stringify({
    pondId, recordedAt: new Date().toISOString(), readings: { PH: value },
  });
  for (const socket of clients) {
    if (socket.readyState === WebSocket.OPEN) socket.send(frame);
  }
}

gateway.on('connection', (socket, request) => {
  socket.on('error', () => socket.terminate());
  if (mode === 'off') return socket.terminate();
  if (request.headers.origin !== origin || request.url !== '/ws/v1/ponds/' + pondId + '/live') {
    return socket.close(1008);
  }
  const timeout = setTimeout(() => socket.terminate(), 3000);
  socket.on('close', () => {
    clearTimeout(timeout);
    clients.delete(socket);
  });
  socket.once('message', raw => {
    clearTimeout(timeout);
    try {
      const auth = JSON.parse(raw.toString());
      if (auth.type !== 'auth' || auth.token !== 'demo') return socket.close(4401);
    } catch {
      return socket.close(4401);
    }
    clients.add(socket);
    publish();
  });
});

setInterval(() => {
  if (auto) value = Math.round((7.4 + Math.sin(Date.now() / 3000) * 0.22) * 100) / 100;
  publish();
}, 1000);

console.log('Ao mô phỏng → ' + origin + '/farmer/ponds/' + pondId);
console.log('Nhập pH (ví dụ 8.25), abc, -1, 15, auto, off, silent hoặc on rồi nhấn Enter.');
createInterface({ input: process.stdin }).on('line', line => {
  const command = line.trim();
  if (!command) return;
  if (command === 'off' || command === 'silent' || command === 'on') {
    mode = command;
    if (mode === 'off') for (const socket of gateway.clients) socket.terminate();
  } else if (command === 'auto') {
    auto = true;
  } else {
    auto = false;
    const n = Number(command.replace(',', '.'));
    value = Number.isFinite(n) ? n : command;
  }
  publish();
});
