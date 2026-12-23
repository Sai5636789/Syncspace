#!/usr/bin/env node
/**
 * WebSocket (STOMP) stress / smoke script — no k6 required.
 *
 * Opens N concurrent STOMP connections to the SyncSpace backend, each
 * subscribes to one workspace topic and sends M chat messages, timing how
 * long each message takes to come back on the topic (delivery latency).
 * Complements tests/load/websocket.js (k6, for larger ramps); this one is
 * for quick local checks with plain Node >= 22 (global WebSocket).
 *
 * Real backend run (token/workspace/channel must belong to a real member):
 *   TOKEN=<jwt> WORKSPACE_ID=<uuid> CHANNEL_ID=<uuid> \
 *     node tests/load/ws-stress.mjs --clients 10 --messages 20
 *   # BASE_URL defaults to ws://localhost:8080/ws
 *
 * Harness self-test (NO backend involved — an in-process STOMP echo server
 * stands in, so the numbers only prove the script's framing/timing works,
 * never backend performance):
 *   node tests/load/ws-stress.mjs --self-test --clients 5 --messages 10
 *   (needs `ws` from collaboration-server: cd collaboration-server && npm install)
 *
 * Exit code 0 only if every client connected and every message echoed.
 */
import { randomUUID } from 'node:crypto';
import { createRequire } from 'node:module';

const args = process.argv.slice(2);
const opt = (name, fallback) => {
  const i = args.indexOf(`--${name}`);
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback;
};
const CLIENTS = Number(opt('clients', '10'));
const MESSAGES = Number(opt('messages', '20'));
const SELF_TEST = args.includes('--self-test');
const BASE_URL = process.env.BASE_URL ?? 'ws://localhost:8080/ws';
const TOKEN = process.env.TOKEN ?? '';
const WORKSPACE_ID = process.env.WORKSPACE_ID ?? (SELF_TEST ? randomUUID() : '');
const CHANNEL_ID = process.env.CHANNEL_ID ?? (SELF_TEST ? randomUUID() : '');

if (!SELF_TEST && (!TOKEN || !WORKSPACE_ID || !CHANNEL_ID)) {
  console.error('TOKEN, WORKSPACE_ID and CHANNEL_ID env vars are required (or use --self-test).');
  process.exit(2);
}

function stompFrame(command, headers, body = '') {
  const lines = [command, ...Object.entries(headers).map(([k, v]) => `${k}:${v}`), '', body];
  return `${lines.join('\n')}\0`;
}

function parseFrames(buffer) {
  const frames = [];
  let rest = buffer;
  for (;;) {
    const end = rest.indexOf('\0');
    if (end < 0) break;
    const raw = rest.slice(0, end).replace(/^\n+/, '');
    rest = rest.slice(end + 1);
    if (!raw) continue;
    const split = raw.indexOf('\n\n');
    const head = split >= 0 ? raw.slice(0, split) : raw;
    const body = split >= 0 ? raw.slice(split + 2) : '';
    const [command, ...headerLines] = head.split('\n');
    const headers = {};
    for (const line of headerLines) {
      const colon = line.indexOf(':');
      if (colon > 0) headers[line.slice(0, colon)] = line.slice(colon + 1);
    }
    frames.push({ command, headers, body });
  }
  return { frames, rest };
}

/** Minimal STOMP echo server for --self-test only. Not a backend stand-in. */
async function startEchoServer() {
  const require = createRequire(new URL('../../collaboration-server/package.json', import.meta.url));
  let WebSocketServer;
  try {
    ({ WebSocketServer } = require('ws'));
  } catch {
    console.error('--self-test needs the `ws` package: cd collaboration-server && npm install');
    process.exit(2);
  }
  const wss = new WebSocketServer({ port: 0 });
  wss.on('connection', (socket) => {
    let buffer = '';
    socket.on('message', (data) => {
      buffer += data.toString();
      const { frames, rest } = parseFrames(buffer);
      buffer = rest;
      for (const frame of frames) {
        if (frame.command === 'CONNECT' || frame.command === 'STOMP') {
          socket.send(stompFrame('CONNECTED', { version: '1.2', 'heart-beat': '0,0' }));
        } else if (frame.command === 'SEND') {
          socket.send(stompFrame('MESSAGE', { destination: frame.headers.destination ?? '' }, frame.body));
        }
      }
    });
  });
  await new Promise((resolve) => wss.on('listening', resolve));
  return { url: `ws://127.0.0.1:${wss.address().port}/ws`, close: () => wss.close() };
}

function runClient(url, index, latencies, errors) {
  return new Promise((resolve) => {
    const socket = new WebSocket(url);
    const pending = new Map(); // idempotencyKey -> sentAt
    let buffer = '';
    let sent = 0;
    const timer = setTimeout(() => {
      errors.push(`client ${index}: timed out (${pending.size} unacked)`);
      socket.close();
      resolve();
    }, 15000);

    const finish = () => {
      clearTimeout(timer);
      socket.close();
      resolve();
    };

    socket.addEventListener('open', () => {
      socket.send(stompFrame('CONNECT', {
        'accept-version': '1.2',
        'heart-beat': '0,0',
        ...(TOKEN ? { Authorization: `Bearer ${TOKEN}` } : {}),
      }));
    });
    socket.addEventListener('error', () => {
      errors.push(`client ${index}: socket error`);
      finish();
    });
    socket.addEventListener('message', (event) => {
      buffer += String(event.data);
      const { frames, rest } = parseFrames(buffer);
      buffer = rest;
      for (const frame of frames) {
        if (frame.command === 'CONNECTED') {
          socket.send(stompFrame('SUBSCRIBE', {
            id: `sub-${index}`,
            destination: `/topic/workspaces/${WORKSPACE_ID}`,
          }));
          for (let m = 0; m < MESSAGES; m++) {
            const key = randomUUID();
            pending.set(key, performance.now());
            socket.send(stompFrame('SEND', {
              destination: `/app/workspaces/${WORKSPACE_ID}/channels/${CHANNEL_ID}/messages`,
              'content-type': 'application/json',
            }, JSON.stringify({ content: `stress ${index}/${m}`, idempotencyKey: key })));
            sent++;
          }
        } else if (frame.command === 'MESSAGE') {
          try {
            const body = JSON.parse(frame.body);
            const key = body.idempotencyKey ?? body.payload?.idempotencyKey;
            if (key && pending.has(key)) {
              latencies.push(performance.now() - pending.get(key));
              pending.delete(key);
              if (pending.size === 0 && sent === MESSAGES) finish();
            }
          } catch { /* non-JSON frame: ignore */ }
        } else if (frame.command === 'ERROR') {
          errors.push(`client ${index}: STOMP ERROR ${frame.headers.message ?? frame.body}`);
          finish();
        }
      }
    });
  });
}

const echo = SELF_TEST ? await startEchoServer() : null;
const url = echo ? echo.url : BASE_URL;
console.log(`${SELF_TEST ? 'SELF-TEST (in-process echo, not backend numbers)' : `target ${url}`}: ` +
  `${CLIENTS} clients x ${MESSAGES} messages`);

const latencies = [];
const errors = [];
const started = performance.now();
await Promise.all(Array.from({ length: CLIENTS }, (_, i) => runClient(url, i, latencies, errors)));
const elapsedMs = performance.now() - started;
echo?.close();

latencies.sort((a, b) => a - b);
const pct = (p) => latencies.length
  ? latencies[Math.min(latencies.length - 1, Math.floor((p / 100) * latencies.length))].toFixed(1)
  : 'n/a';
console.log(`echoed ${latencies.length}/${CLIENTS * MESSAGES} messages in ${elapsedMs.toFixed(0)} ms`);
console.log(`delivery latency ms: p50=${pct(50)} p95=${pct(95)} max=${latencies.length ? latencies.at(-1).toFixed(1) : 'n/a'}`);
if (errors.length) console.log(`errors:\n  ${errors.join('\n  ')}`);
process.exit(errors.length === 0 && latencies.length === CLIENTS * MESSAGES ? 0 : 1);
