// 走 Vite 代理（localhost:5173）验证 WebSocket 升级与实时推送，模拟真实浏览器访问方式
const API = 'http://127.0.0.1:5173/api'
const WS = 'ws://127.0.0.1:5173/api/ws/order'

async function login(u, p) {
  const r = await fetch(`${API}/auth/login`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ username: u, password: p }) })
  const j = await r.json()
  if (j.code !== 200) throw new Error(`login ${u} ${j.code} ${j.message}`)
  return j.data
}

const orderId = process.argv[2]
const stu = await login('20210001', 'Stu@Campus2026')
const mer = await login('13900000001', 'Mch@Campus2026')

const merWs = new WebSocket(`${WS}?token=${mer.token}`)
const got = []
await new Promise((res, rej) => { merWs.onopen = res; merWs.onerror = () => rej(new Error('代理 WS 握手失败')) })
merWs.onmessage = (e) => { try { got.push(JSON.parse(e.data)) } catch {} }

const text = `PROXY-${Date.now()}`
const r = await fetch(`${API}/chat/${orderId}/messages`, {
  method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${stu.token}` },
  body: JSON.stringify({ content: text })
})
console.log('REST via 5173 代理:', (await r.json()).code)
await new Promise((ok) => setTimeout(ok, 1500))
const hit = got.find((m) => m.type === 'CHAT' && m.data?.content === text)
console.log(hit ? 'PASS  经 Vite 代理的 WebSocket 实时收到消息' : 'FAIL  代理后未收到消息')
merWs.close()
process.exit(hit ? 0 : 1)
