import fs from 'node:fs';

const HTTP = 'http://127.0.0.1:8081/api';
const WS = 'ws://127.0.0.1:8081/api/ws/order';
const STU_USER = '20210001';
const STU_PASS = 'Stu@Campus2026';
const ADMIN_USER = 'admin';
const ADMIN_PASS = 'Adm@Campus#2026';
const SUPPORT_ROOM = 'SUPPORT:U000000000000000000000000000001';

function sleep(ms) { return new Promise(r => setTimeout(r, ms)); }
function pct(arr, p) {
  const a = [...arr].sort((x, y) => x - y);
  if (!a.length) return 0;
  return a[Math.min(a.length - 1, Math.round((a.length - 1) * p))];
}
function avg(arr) { return arr.length ? arr.reduce((a, b) => a + b, 0) / arr.length : 0; }

async function login(username, password) {
  const r = await fetch(`${HTTP}/auth/login`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password })
  });
  const j = await r.json();
  if (j.code !== 200) throw new Error('login failed: ' + j.message);
  return j.data.token;
}

class Client {
  constructor(token) {
    this.token = token;
    this.ws = null;
    this.messages = [];
    this.waiters = [];
    this.openedAt = 0;
  }
  connect() {
    return new Promise((resolve, reject) => {
      let done = false;
      const start = performance.now();
      let ws;
      try {
        ws = new WebSocket(`${WS}?token=${encodeURIComponent(this.token)}`);
      } catch (e) { return reject(e); }
      this.ws = ws;
      const timer = setTimeout(() => { if (!done) { done = true; reject(new Error('connect timeout')); } }, 5000);
      ws.onopen = () => {
        if (done) return; done = true; clearTimeout(timer);
        this.openedAt = performance.now();
        this.connectMs = this.openedAt - start;
        resolve(this);
      };
      ws.onerror = () => { if (!done) { /* onclose handles */ } };
      ws.onclose = (ev) => {
        if (!done) { done = true; clearTimeout(timer); reject(new Error('closed ' + ev.code)); }
        for (const w of this.waiters) w.reject(new Error('socket closed'));
        this.waiters = [];
      };
      ws.onmessage = (ev) => {
        let msg;
        try { msg = JSON.parse(ev.data); } catch { msg = { type: 'RAW', data: ev.data }; }
        msg._at = performance.now();
        this.messages.push(msg);
        for (const w of this.waiters.slice()) {
          if (w.pred(msg)) {
            this.waiters = this.waiters.filter(x => x !== w);
            w.resolve(msg);
          }
        }
      };
    });
  }
  waitFor(pred, timeout = 5000) {
    const found = this.messages.find(pred);
    if (found) return Promise.resolve(found);
    return new Promise((resolve, reject) => {
      const w = { pred, resolve, reject };
      this.waiters.push(w);
      setTimeout(() => {
        this.waiters = this.waiters.filter(x => x !== w);
        reject(new Error('message timeout'));
      }, timeout);
    });
  }
  sendRaw(s) { this.ws.send(s); }
  close() { try { this.ws.close(); } catch {} }
}

async function expectReject(token, label) {
  const t0 = performance.now();
  try {
    const c = new Client(token);
    await c.connect();
    c.close();
    return { label, rejected: false, ms: Math.round(performance.now() - t0) };
  } catch {
    return { label, rejected: true, ms: Math.round(performance.now() - t0) };
  }
}

async function sendSupportMessage(adminToken, content) {
  const r = await fetch(`${HTTP}/chat/${encodeURIComponent(SUPPORT_ROOM)}/messages`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${adminToken}` },
    body: JSON.stringify({ content, msgType: 1 })
  });
  const j = await r.json();
  if (j.code !== 200) throw new Error('admin send failed: ' + j.message);
  return j.data;
}

async function run() {
  const studentToken = await login(STU_USER, STU_PASS);
  const adminToken = await login(ADMIN_USER, ADMIN_PASS);
  const result = { time: new Date().toISOString(), functional: {}, perf: [], };

  // ---- 功能：无 token / 错误 token 握手拒绝 ----
  result.functional.missingToken = await expectReject('', 'missing-token');
  result.functional.invalidToken = await expectReject('not-a-jwt', 'invalid-token');

  // ---- 功能：合法连接 + ping/pong ----
  const c = await new Client(studentToken).connect();
  const pingAt = performance.now();
  c.sendRaw('ping');
  const pong = await c.waitFor(m => m.type === 'PONG', 3000);
  result.functional.pong = { ok: !!pong, rttMs: Math.round(pong._at - pingAt) };

  // ---- 功能：管理员发客服消息，学生 WebSocket 实时收到 ----
  const content = `__ws_test_${Date.now()}`;
  const t0 = performance.now();
  const sent = await sendSupportMessage(adminToken, content);
  const chat = await c.waitFor(m => m.type === 'CHAT' && m.data?.content === content, 5000);
  result.functional.push = {
    ok: chat.data?.id === sent.id,
    latencyMs: Math.round(chat._at - t0),
    messageId: sent.id,
  };
  c.close();
  await sleep(300);

  // ---- 性能：并发连接 + 心跳 + 广播推送 ----
  for (const n of [50, 100, 200]) {
    const started = performance.now();
    const clients = Array.from({ length: n }, () => new Client(studentToken));
    const openResults = await Promise.allSettled(clients.map(x => x.connect()));
    const opened = [];
    openResults.forEach((r, i) => { if (r.status === 'fulfilled') opened.push(clients[i]); });
    const connectWallMs = performance.now() - started;
    const connectMs = opened.map(x => x.connectMs);

    // 心跳
    const pingTimes = [];
    const pingPromises = opened.map(async (x) => {
      const t = performance.now();
      x.sendRaw('ping');
      await x.waitFor(m => m.type === 'PONG', 5000);
      pingTimes.push(performance.now() - t);
    });
    const pingSettled = await Promise.allSettled(pingPromises);
    const pingOk = pingSettled.filter(r => r.status === 'fulfilled').length;

    // 管理员广播一条客服消息，所有学生连接都应收到
    const msgContent = `__ws_perf_${n}_${Date.now()}`;
    const pushStart = performance.now();
    await sendSupportMessage(adminToken, msgContent);
    const pushPromises = opened.map(x => x.waitFor(m => m.type === 'CHAT' && m.data?.content === msgContent, 8000)
      .then(m => m._at - pushStart));
    const pushSettled = await Promise.allSettled(pushPromises);
    const pushLats = pushSettled.filter(r => r.status === 'fulfilled').map(r => r.value);

    result.perf.push({
      connections: n,
      opened: opened.length,
      connectWallMs: Math.round(connectWallMs),
      connectAvgMs: Math.round(avg(connectMs)),
      connectP95Ms: Math.round(pct(connectMs, 0.95)),
      pingOk,
      pingAvgMs: Math.round(avg(pingTimes)),
      pingP95Ms: Math.round(pct(pingTimes, 0.95)),
      pushReceived: pushLats.length,
      pushAvgMs: Math.round(avg(pushLats)),
      pushP95Ms: Math.round(pct(pushLats, 0.95)),
    });
    opened.forEach(x => x.close());
    await sleep(800);
  }

  fs.mkdirSync('perf/results', { recursive: true });
  fs.writeFileSync('perf/results/ws-test.json', JSON.stringify(result, null, 2));
  console.log(JSON.stringify(result, null, 2));
}

run().catch(e => { console.error(e); process.exit(1); });
