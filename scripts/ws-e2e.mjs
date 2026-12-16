// 订单群聊实时链路端到端验证：学生 REST 发送 → 商家 WS 收到；商家 WS 发送 → 学生 WS 收到；撤回广播。
const BASE = 'http://127.0.0.1:8081/api'
const WS = 'ws://127.0.0.1:8081/api/ws/order'

async function login(username, password) {
  const r = await fetch(`${BASE}/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password })
  })
  const j = await r.json()
  if (j.code !== 200) throw new Error(`login ${username} -> ${j.code} ${j.message}`)
  return j.data
}

function openSocket(token, label) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`${WS}?token=${token}`)
    const inbox = []
    const waiters = []
    ws.onmessage = (e) => {
      let p
      try { p = JSON.parse(e.data) } catch { return }
      inbox.push(p)
      for (const w of [...waiters]) {
        if (w.test(p)) { waiters.splice(waiters.indexOf(w), 1); w.res(p) }
      }
    }
    ws.onerror = () => reject(new Error(`${label} ws error`))
    ws.onopen = () => {
      const api = {
        label, ws, inbox,
        /** 等一条满足条件的帧（按内容匹配，避免拿到队列里的旧消息） */
        waitFor(type, pred, ms = 6000) {
          const hit = inbox.find((m) => m.type === type && pred(m))
          if (hit) return Promise.resolve(hit)
          return new Promise((res, rej) => {
            waiters.push({ test: (m) => m.type === type && pred(m), res })
            setTimeout(() => rej(new Error(`${label} 等 ${type} 超时`)), ms)
          })
        },
        send(obj) { ws.send(JSON.stringify(obj)) }
      }
      resolve(api)
    }
  })
}

const results = []
function check(name, ok, extra = '') {
  results.push({ name, ok })
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? ' | ' + extra : ''}`)
}

const orderId = process.argv[2]
if (!orderId) throw new Error('用法: node ws-e2e.mjs <orderId>')

const stu = await login('20210001', 'Stu@Campus2026')
const mer = await login('13900000001', 'Mch@Campus2026')
console.log(`学生=${stu.userId} 商家=${mer.userId} 订单=${orderId}`)

const stuWs = await openSocket(stu.token, '学生')
const merWs = await openSocket(mer.token, '商家')
check('两侧 WebSocket 握手成功', stuWs.ws.readyState === 1 && merWs.ws.readyState === 1)

// 心跳
stuWs.ws.send('ping')
const pong = await stuWs.waitFor('PONG', () => true).catch(() => null)
check('心跳 ping → PONG', !!pong)

// 1. 学生 REST 发送，商家应实时收到
const text1 = `E2E-REST-${Date.now()}`
const r1 = await fetch(`${BASE}/chat/${orderId}/messages`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${stu.token}` },
  body: JSON.stringify({ content: text1 })
})
const j1 = await r1.json()
check('REST 发送返回 200', j1.code === 200, `fromUserName=${j1.data?.fromUserName}`)
const got1 = await merWs.waitFor('CHAT', (m) => m.data?.content === text1).catch(() => null)
check('商家实时收到学生消息', got1?.data?.content === text1, got1?.data?.content)

// 2. 商家通过 WebSocket 发送，学生应实时收到
const text2 = `E2E-WS-${Date.now()}`
merWs.send({ type: 'CHAT', orderId, content: text2 })
const got2 = await stuWs.waitFor('CHAT', (m) => m.data?.content === text2, 8000).catch(() => null)
check('学生实时收到商家消息', got2?.data?.content === text2, got2?.data?.content)
check('WS 发送的消息也落了昵称', !!got2?.data?.fromUserName, got2?.data?.fromUserName)

// 3. 撤回广播
const recallResp = await fetch(`${BASE}/chat/${orderId}/messages/${got2?.data?.id}/recall`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${mer.token}` }
})
const j3 = await recallResp.json()
console.log('recall resp:', JSON.stringify(j3))
check('撤回接口返回 200', j3.code === 200)
const got3 = await stuWs.waitFor('CHAT_RECALL', (m) => m.data?.messageId === got2?.data?.id, 6000).catch(() => null)
check('对方收到撤回广播', !!got3)

// 4. 未知帧不断连
stuWs.send({ type: 'UNKNOWN', orderId })
await new Promise((r) => setTimeout(r, 300))
check('未知帧不打断连接', stuWs.ws.readyState === 1)

// 5. 非参与者被拒
const riderB = await login('13700000002', 'Rid@Campus2026')
const r5 = await fetch(`${BASE}/chat/${orderId}/messages`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${riderB.token}` },
  body: JSON.stringify({ content: '我不该看到这个群' })
})
const j5 = await r5.json()
check('非参与者被 403 拒绝', j5.code === 403, j5.message)

stuWs.ws.close(); merWs.ws.close()
const failed = results.filter((r) => !r.ok)
console.log(`\n汇总: ${results.length - failed.length}/${results.length} 通过`)
process.exit(failed.length ? 1 : 0)
