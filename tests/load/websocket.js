import ws from 'k6/ws';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

// WebSocket load test: N concurrent users connect to STOMP, subscribe to
// one workspace topic, and send chat messages. A message the sender
// receives back on the topic counts as a round trip; its duration is the
// delivery latency. Run with:
//   k6 run -e BASE_URL=http://localhost:8080 -e TOKEN=<jwt> \
//     -e WORKSPACE_ID=<uuid> -e CHANNEL_ID=<uuid> tests/load/websocket.js
// The JWT, workspace, and channel must belong to a real member; create
// them with the API first (see docs/api-contracts.md). VU count comes
// from the scenario target, so the same script runs 10 / 50 / 100.
//
// 2026-11-29 fix: the original script sent the chat message inside a
// `socket.setTimeout(..., 3000)` callback. k6 closes the socket when that
// timeout fires, so the session always ended at exactly 3 s — the echo
// never arrived, `ws_message_delivery` recorded zero samples, and the
// close fired the `error` handler once per iteration (spurious
// `ws_connect_failed` = iterations, while every handshake was 101).
// The message is now sent immediately after SUBSCRIBE (STOMP frames are
// processed in order, so the subscription is registered before the SEND),
// and a single 5 s timeout bounds the session and counts a send failure
// only if the echo has not arrived by then.
//
// 2026-11-29 fix 3: the idempotency key must be a UUID. The original
// `k6-${__VU}-${Date.now()}` is not a UUID, so the server rejected every
// SEND (VALIDATION_FAILED on /user/queue/errors, never subscribed to by
// this script) — 0 messages persisted, 0 echoes, every send hit the 5 s
// bound. Verified: after the CONNECT fix, ws_msgs_sent was 3/iteration
// and ws_msgs_received was 1/iteration (CONNECTED only), with 0 rows in
// the messages table.
//
// 2026-11-29 fix 2 (root cause of the silence): the CONNECT frame carried
// ONLY the `Authorization` header. Spring's STOMP handler silently drops
// a CONNECT with no `accept-version` header — no CONNECTED, no ERROR,
// session stays open. Verified by A/B probe: Authorization-only CONNECT
// → no reply in 6 s; the same frame plus `accept-version` and
// `heart-beat` → CONNECTED in ~10 ms (HTTP Authorization header on the
// upgrade was ruled out as a cause). STOMP.js in the browser always sends
// both headers, which is why the app itself never hit this.

const BASE_URL = (__ENV.BASE_URL ?? 'http://localhost:8080').replace(/^http/, 'ws');
const TOKEN = __ENV.TOKEN ?? '';
const WORKSPACE_ID = __ENV.WORKSPACE_ID ?? '';
const CHANNEL_ID = __ENV.CHANNEL_ID ?? '';

export const options = {
  scenarios: {
    websocket_load: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: '20s', target: Number(__ENV.VUS ?? 10) },
        { duration: '40s', target: Number(__ENV.VUS ?? 10) },
        { duration: '10s', target: 0 },
      ],
      gracefulRampDown: '10s',
    },
  },
  thresholds: {
    ws_message_delivery: ['p(95)<1000'],
    ws_connect_failed: ['rate<0.05'],
    ws_send_failed: ['rate<0.01'],
  },
};

const deliveryLatency = new Trend('ws_message_delivery');
const connectFailed = new Counter('ws_connect_failed');
const sendFailed = new Counter('ws_send_failed');

function stompFrame(command, headers, body) {
  const lines = [command];
  for (const [key, value] of Object.entries(headers)) {
    lines.push(`${key}:${value}`);
  }
  lines.push('', body ?? '');
  return `${lines.join('\n')}\0`;
}

/**
 * UUID v4 for the idempotency key. The server's SendMessageRequest
 * declares `clientMessageId` as a UUID — a non-UUID string (the original
 * `k6-${__VU}-${Date.now()}`) fails deserialization, the handler answers
 * VALIDATION_FAILED on /user/queue/errors (which this script never
 * subscribes to), and the message is never persisted or broadcast.
 * Same fallback the frontend's newClientMessageId() uses.
 */
function uuidv4() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16);
  });
}

export default function () {
  const url = `${BASE_URL}/ws`;
  const res = ws.connect(url, { headers: { Authorization: `Bearer ${TOKEN}` } }, (socket) => {
    let connected = false;
    const sentAt = new Map();

    socket.on('open', () => {
      socket.send(stompFrame('CONNECT', {
        'accept-version': '1.2,1.1,1.0',
        'heart-beat': '10000,10000',
        Authorization: `Bearer ${TOKEN}`,
      }));
      // Safety net: a session that never reaches CONNECTED is closed after
      // 10 s. Healthy sessions end well before this (echo, or the 5 s bound).
      socket.setTimeout(() => {
        if (!connected) {
          connectFailed.add(1);
          socket.close();
        }
      }, 10000);
    });

    socket.on('message', (data) => {
      const text = data.toString();
      if (text.startsWith('CONNECTED')) {
        connected = true;
        socket.send(stompFrame('SUBSCRIBE', {
          id: 'sub-0',
          destination: `/topic/workspaces/${WORKSPACE_ID}/messages`,
        }));
        const clientMessageId = uuidv4();
        sentAt.set(clientMessageId, Date.now());
        const payload = JSON.stringify({
          channelId: CHANNEL_ID,
          clientMessageId,
          body: `load test from VU ${__VU}`,
        });
        socket.send(stompFrame('SEND', {
          destination: `/app/workspaces/${WORKSPACE_ID}/chat`,
          'content-type': 'application/json',
        }, payload));
        // Bound the session: if the echo has not arrived in 5 s, count a
        // send failure. The socket closes when this timeout fires.
        socket.setTimeout(() => {
          if (sentAt.has(clientMessageId)) {
            sendFailed.add(1);
            sentAt.delete(clientMessageId);
          }
          socket.close();
        }, 5000);
        return;
      }
      if (text.startsWith('MESSAGE')) {
        const jsonStart = text.indexOf('{');
        if (jsonStart === -1) {
          return;
        }
        try {
          const envelope = JSON.parse(text.slice(jsonStart).replace(/\0$/, ''));
          const clientId = envelope?.payload?.message?.clientMessageId;
          if (clientId && sentAt.has(clientId)) {
            deliveryLatency.add(Date.now() - sentAt.get(clientId));
            sentAt.delete(clientId);
            socket.close();
          }
        } catch {
          // A non-JSON frame is not a delivery; ignore it.
        }
      }
    });

    socket.on('error', () => {
      // Only count errors before CONNECTED. A close after the session
      // timeout can fire the error handler on some runtimes.
      if (!connected) {
        connectFailed.add(1);
      }
    });
  });

  check(res, { 'websocket connected': (r) => r && r.status === 101 });
  sleep(1);
}
