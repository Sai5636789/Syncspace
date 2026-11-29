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

export default function () {
  const url = `${BASE_URL}/ws`;
  const res = ws.connect(url, { headers: { Authorization: `Bearer ${TOKEN}` } }, (socket) => {
    let connected = false;
    const sentAt = new Map();

    socket.on('open', () => {
      socket.send(stompFrame('CONNECT', { Authorization: `Bearer ${TOKEN}` }));
    });

    socket.on('message', (data) => {
      const text = data.toString();
      if (text.startsWith('CONNECTED')) {
        connected = true;
        socket.send(stompFrame('SUBSCRIBE', {
          id: 'sub-0',
          destination: `/topic/workspaces/${WORKSPACE_ID}/messages`,
        }));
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
          }
        } catch {
          // A non-JSON frame is not a delivery; ignore it.
        }
      }
    });

    socket.on('error', () => {
      connectFailed.add(1);
    });

    socket.setTimeout(() => {
      if (!connected) {
        connectFailed.add(1);
        socket.close();
        return;
      }
      const clientMessageId = `k6-${__VU}-${Date.now()}`;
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
      socket.setTimeout(() => {
        if (sentAt.has(clientMessageId)) {
          sendFailed.add(1);
          sentAt.delete(clientMessageId);
        }
        socket.close();
      }, 5000);
    }, 3000);
  });

  check(res, { 'websocket connected': (r) => r && r.status === 101 });
  sleep(1);
}
