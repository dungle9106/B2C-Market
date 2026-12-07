#!/usr/bin/env node
// Simulated shoppers on the products with real photos (shops @shoppi.real and @shoppi.open): over the last N days,
// each buyer comes back now and then, searches, looks at products of the kinds they like, likes some, adds to cart,
// sometimes checks out (COD), sometimes leaves the cart; orders go through confirmed -> shipping -> delivered (a few
// are cancelled), delivered orders get reviews. Everything goes through the real API (stock, sold count, shipping fee,
// view history, analytics events), then the dates are moved back in the database (psql), like scripts/seed-demo.mjs.
//
// These are SIMULATED people and orders (accounts buyerNNN@shoppi.sim), for demo and for the AI models - not real
// customers. Some buyers stop coming after a while (churn), tastes differ by buyer, a few products sell much more.
//
//   node scripts/simulate-shopping.mjs                       backend on http://localhost:8081, local PostgreSQL
//   options: --api <url>  --buyers <n> (120)  --days <n> (120)  --seed <n>  --keep-sold-count
//   psql reads PGHOST, PGPORT (5433), PGUSER (postgres), PGPASSWORD (123456), PGDATABASE (marketplace), PSQL (path)
//
// --keep-sold-count: by default the "sold" counter of the @shoppi.real products is first put back to its value before
// it was raised by hand (table backup_products_20261125, if it exists), so the counter shows what was really ordered.
import { execFileSync } from 'node:child_process'
import fs from 'node:fs'
import { REVIEWS } from './demo-data/catalog.mjs'

const args = process.argv.slice(2)
const opt = (name, def) => { const i = args.indexOf(name); return i >= 0 && args[i + 1] ? args[i + 1] : def }
const API = opt('--api', 'http://localhost:8081/api').replace(/\/$/, '')
const ADMIN = opt('--admin', 'admin@marketplace.local')
const ADMIN_PW = opt('--admin-password', 'Admin@123')
const BUYERS = Number(opt('--buyers', 120))
const DAYS = Number(opt('--days', 120))
const PASSWORD = 'Demo@1234'
const DOMAIN = 'shoppi.sim'
const log = (...m) => console.log(...m)
const sleep = (ms) => new Promise(r => setTimeout(r, ms))
let seed = Number(opt('--seed', 20261206))
const rand = () => { seed = (seed * 1664525 + 1013904223) % 4294967296; return seed / 4294967296 }   // repeatable
const pick = (list) => list[Math.floor(rand() * list.length)]
const weighted = (list, w) => {
  let total = 0
  for (const x of list) total += w(x)
  let r = rand() * total
  for (const x of list) { r -= w(x); if (r <= 0) return x }
  return list[list.length - 1]
}

// ---------- api, psql ----------
async function call(method, p, token, body) {
  const r = await fetch(API + p, {
    method,
    headers: { ...(body === undefined ? {} : { 'Content-Type': 'application/json' }), ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await r.text()
  let data = text
  try { data = JSON.parse(text) } catch { /* plain text */ }
  return { status: r.status, data }
}
async function ok(method, p, token, body) {
  const r = await call(method, p, token, body)
  if (r.status >= 300) throw new Error(`${method} ${p} -> ${r.status} ${JSON.stringify(r.data).slice(0, 250)}`)
  return r.data
}
function findPsql() {
  if (process.env.PSQL) return process.env.PSQL
  const root = 'C:/Program Files/PostgreSQL'
  if (process.platform === 'win32' && fs.existsSync(root)) {
    for (const v of fs.readdirSync(root).sort((a, b) => Number(b) - Number(a))) {
      if (fs.existsSync(`${root}/${v}/bin/psql.exe`)) return `${root}/${v}/bin/psql.exe`
    }
  }
  return 'psql'
}
const PSQL = findPsql()
function psql(sqlText) {
  return execFileSync(PSQL, ['-v', 'ON_ERROR_STOP=1', '-q', '-At', '-F', '\t',
    '-h', process.env.PGHOST || '127.0.0.1', '-p', process.env.PGPORT || '5433',
    '-U', process.env.PGUSER || 'postgres', '-d', process.env.PGDATABASE || 'marketplace'],
  { input: "SET client_encoding = 'UTF8';\n" + sqlText, encoding: 'utf8', maxBuffer: 64 * 1024 * 1024,
    env: { ...process.env, PGPASSWORD: process.env.PGPASSWORD || '123456', PGSSLMODE: process.env.PGSSLMODE || 'disable' } })
}
const rows = (sqlText) => psql(sqlText).split(/\r?\n/).filter(Boolean).map(l => l.split('\t'))
const q = (s) => `'${String(s).replace(/'/g, "''")}'`
// timestamps are stored as Vietnam local time without zone
const local = (d) => `'${new Date(d.getTime() + 7 * 3600e3).toISOString().slice(0, 23).replace('T', ' ')}'::timestamp`
function momentDaysAgo(daysAgo) {
  const hour = weighted([8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23], h => (h >= 19 && h <= 22 ? 3 : h === 12 ? 2 : 1))
  const vnNow = new Date(Date.now() + 7 * 3600e3)
  const d = new Date(Date.UTC(vnNow.getUTCFullYear(), vnNow.getUTCMonth(), vnNow.getUTCDate() - daysAgo, hour - 7, Math.floor(rand() * 60), Math.floor(rand() * 60)))
  return d > new Date() ? new Date(Date.now() - (1 + rand() * 3) * 3600e3) : d
}
const addMinutes = (d, m) => new Date(d.getTime() + m * 60e3)

// ---------- 0. backend, products ----------
log(`Shoppi: mô phỏng ${BUYERS} người mua trong ${DAYS} ngày -> ${API}`)
for (let i = 0; ; i++) {
  try { if ((await fetch(API + '/categories')).ok) break } catch { /* not up yet */ }
  if (i === 0) log('Đang chờ backend khởi động...')
  if (i > 180) throw new Error('Không kết nối được backend tại ' + API)
  await sleep(1000)
}
psql('select 1;')
const admin = (await ok('POST', '/auth/login', null, { email: ADMIN, password: ADMIN_PW })).token

if (!args.includes('--keep-sold-count') && rows(`select to_regclass('backup_products_20261125') is not null;`)[0][0] === 't') {
  psql(`update products p set sold_count = b.sold_count from backup_products_20261125 b, shops s, users u
        where b.id = p.id and s.id = p.shop_id and u.id = s.seller_id and u.email like '%@shoppi.real';`)
  log('   Đã trả "đã bán" của các shop @shoppi.real về giá trị thật trước khi mô phỏng')
}

const products = rows(`
  select p.id, p.shop_id, coalesce(c.parent_id, c.id), p.category_id, p.price, (select min(v.id) from product_variants v where v.product_id = p.id), p.name
  from products p join shops s on s.id = p.shop_id join users u on u.id = s.seller_id left join categories c on c.id = p.category_id
  where p.active and s.active and (u.email like '%@shoppi.real' or u.email like '%@shoppi.open');`)
  .map(([id, shop, parent, category, price, variant, name]) => ({ id: +id, shop: +shop, parent: +parent, category: +category, price: +price, variant: variant ? +variant : null, name }))
if (products.length < 20) throw new Error(`Chỉ có ${products.length} sản phẩm của shop thật: chạy seed-real-products.mjs / seed-open-products.mjs trước`)
// a few products are bestsellers, most sell a little
for (const p of products) p.pop = Math.pow(0.15 + rand(), 3)
const ids = products.map(p => p.id).join(',')
psql(`update products set stock = greatest(stock, 600) where id in (${ids});
      update product_variants set stock = greatest(stock, 200) where product_id in (${ids});`)
const parents = [...new Set(products.map(p => p.parent))]
const byParent = Object.fromEntries(parents.map(c => [c, products.filter(p => p.parent === c)]))
// everyday categories are liked by more people
const parentWeight = (c) => ({ 76: 6, 4: 5, 89: 4, 1: 4, 2: 4, 42: 3, 3: 3, 47: 2.5, 85: 2 }[c] || 1.5) * Math.sqrt(byParent[c].length)
log(`   ${products.length} sản phẩm của ${new Set(products.map(p => p.shop)).size} shop, ${parents.length} ngành hàng`)

// ---------- 1. buyers ----------
log('1/4 Tạo người mua...')
const FAMILY = ['Nguyễn', 'Trần', 'Lê', 'Phạm', 'Hoàng', 'Huỳnh', 'Phan', 'Vũ', 'Võ', 'Đặng', 'Bùi', 'Đỗ', 'Hồ', 'Ngô', 'Dương', 'Lý', 'Trương', 'Đinh', 'Mai', 'Lâm']
const GIVEN = ['Minh Anh', 'Gia Hân', 'Bảo Châu', 'Khánh Linh', 'Thanh Hương', 'Ngọc Hà', 'Thu Hà', 'Mỹ Duyên', 'Phương Thảo', 'Hồng Nhung',
  'Quốc Bảo', 'Đức Minh', 'Hoàng Long', 'Tuấn Anh', 'Văn Hùng', 'Minh Tuấn', 'Gia Huy', 'Trọng Nghĩa', 'Hữu Phước', 'Công Danh',
  'Thị Lan', 'Thị Hoa', 'Văn Tài', 'Kim Ngân', 'Anh Thư', 'Nhật Minh', 'Thùy Dung', 'Hải Đăng', 'Diệu Linh', 'Quang Vinh']
const PLACES = [['TP. Hồ Chí Minh', 'Quận 7', 'Tân Phong'], ['TP. Hồ Chí Minh', 'Thủ Đức', 'Linh Trung'], ['TP. Hồ Chí Minh', 'Gò Vấp', 'Phường 10'],
  ['Hà Nội', 'Cầu Giấy', 'Dịch Vọng Hậu'], ['Hà Nội', 'Thanh Xuân', 'Khương Trung'], ['Hà Nội', 'Hà Đông', 'Văn Quán'], ['Đà Nẵng', 'Liên Chiểu', 'Hòa Khánh Bắc'],
  ['Hải Phòng', 'Lê Chân', 'Dư Hàng Kênh'], ['Cần Thơ', 'Ninh Kiều', 'Xuân Khánh'], ['TP. Hồ Chí Minh', 'Thủ Dầu Một', 'Hiệp Thành'], ['Đồng Nai', 'Biên Hòa', 'Trảng Dài'],
  ['Khánh Hòa', 'Nha Trang', 'Vĩnh Hải'], ['Huế', 'Thuận Hóa', 'Phú Hội'], ['Nghệ An', 'Vinh', 'Hưng Dũng'], ['Lâm Đồng', 'Đà Lạt', 'Phường 9']]
const STREETS = ['Nguyễn Văn Linh', 'Lê Văn Việt', 'Quang Trung', 'Trần Duy Hưng', 'Nguyễn Trãi', 'Hùng Vương', 'Lê Duẩn', 'Phan Đăng Lưu', 'Hai Bà Trưng', 'Nguyễn Thị Minh Khai']
const DEVICES = ['Chrome trên Windows', 'Shoppi App trên Android', 'Shoppi App trên iPhone', 'Safari trên iPhone', 'Chrome trên Android', 'Edge trên Windows']

const settingsBefore = (await ok('GET', '/admin/settings', admin)).registerPerIp
const restoreLimit = async () => { if (settingsBefore < 200) await call('PUT', '/admin/settings', admin, { registerPerIp: settingsBefore }) }
if (settingsBefore < 200) await ok('PUT', '/admin/settings', admin, { registerPerIp: 1000 })
process.on('uncaughtException', async (e) => { await restoreLimit(); console.error(e); process.exit(1) })
const buyers = []
try {
  for (let i = 0; i < BUYERS; i++) {
    const name = `${FAMILY[(i * 7) % FAMILY.length]} ${GIVEN[(i * 11 + Math.floor(i / 30)) % GIVEN.length]}`
    const [province, district, ward] = PLACES[i % PLACES.length]
    const email = `buyer${String(i + 1).padStart(3, '0')}@${DOMAIN}`
    const phone = `03${String(60000000 + i * 734521).slice(0, 8)}`
    const r = await call('POST', '/auth/register', null, { email, password: PASSWORD, fullName: name, phone })
    if (r.status >= 300 && r.status !== 400 && r.status !== 409) throw new Error(`register ${email}: ${r.status} ${JSON.stringify(r.data)}`)
    const token = (await ok('POST', '/auth/login', null, { email, password: PASSWORD })).token
    let addresses = await ok('GET', '/buyer/addresses', token)
    if (!addresses.length) {
      await ok('POST', '/buyer/addresses', token, { recipientName: name, phone, addressLine: `${10 + (i * 13) % 300} ${STREETS[i % STREETS.length]}`, ward, district, province })
      addresses = await ok('GET', '/buyer/addresses', token)
    }
    // taste: 2-4 kinds of products, a budget, how often they come, when they joined, whether they stop coming
    const likes = []
    while (likes.length < 2 + Math.floor(rand() * 3)) { const c = weighted(parents, parentWeight); if (!likes.includes(c)) likes.push(c) }
    const joined = Math.floor(DAYS * (0.15 + rand() * 0.85))
    buyers.push({
      email, name, token, addressId: addresses[0].id, likes, liked: new Set(), orders: [],
      budget: weighted([300000, 800000, 2000000, 6000000, 20000000], b => ({ 300000: 3, 800000: 4, 2000000: 3, 6000000: 1.5, 20000000: 0.5 }[b])),
      rate: Math.min(0.7, 0.04 + Math.pow(rand(), 2) * 0.5),
      joined, stops: rand() < 0.25 ? Math.floor(joined * rand() * 0.8) : -1,
      device: pick(DEVICES), ip: `113.${160 + (i % 40)}.${(i * 37) % 255}.${(i * 91) % 255}`
    })
  }
} finally {
  await restoreLimit()
}
const userIds = Object.fromEntries(rows(`select email, id from users where email like '%@${DOMAIN}';`).map(([e, id]) => [e, +id]))
for (const b of buyers) b.id = userIds[b.email]
log(`   ${buyers.length} người mua (${buyers.filter(b => b.stops >= 0).length} người sẽ ngừng mua sau một thời gian)`)

// ---------- 2. sessions, day by day ----------
log('2/4 Mô phỏng mua sắm từng ngày (có thể mất vài phút)...')
const choose = (b) => {
  for (let tries = 0; tries < 20; tries++) {
    const parent = rand() < 0.8 ? pick(b.likes) : pick(parents)
    const p = weighted(byParent[parent], x => x.pop)
    if (rand() < Math.min(1, (b.budget / p.price) ** 0.7)) return p
  }
  return weighted(products.filter(p => p.price <= b.budget), x => x.pop) || pick(products)
}
const sessions = []     // { buyer, moment, t0, t1 } for moving the dates of what the session recorded
const searches = {}     // day -> keyword -> count
const sqlLogins = []
const stats = { sessions: 0, views: 0, likes: 0, carts: 0, abandoned: 0, orders: 0, failed: 0 }
// what a buyer types to find the product: the first 2-3 words of its name, without sizes/quantities ("thớt gỗ", "nước mắm nam")
const keyword = (name) => {
  const words = name.toLowerCase().replace(/[^\p{L}\p{N} ]/gu, ' ').split(/\s+/).filter(w => w && !/\d/.test(w))
  return words.slice(0, rand() < 0.35 ? 3 : 2).join(' ')
}
// the key of search_keyword_daily, as TrendingService writes it (no accents, lower case)
const normKey = (s) => s.normalize('NFD').replace(/\p{M}/gu, '').replace(/đ/g, 'd').replace(/Đ/g, 'D').toLowerCase().replace(/\s+/g, ' ').trim()

async function session(b, daysAgo) {
  const moment = momentDaysAgo(daysAgo)
  const t0 = new Date(Date.now() - 1500)
  stats.sessions++
  sqlLogins.push(`insert into login_events (created_at, user_id, result, method, ip, email, device_label, new_device) values (${local(addMinutes(moment, -1))}, ${b.id}, 'SUCCESS', 'PASSWORD', ${q(b.ip)}, ${q(b.email)}, ${q(b.device)}, false);`)
  const viewed = []
  const n = 2 + Math.floor(rand() * 6)
  for (let k = 0; k < n; k++) {
    const p = choose(b)
    if (k === 0 && rand() < 0.45) {
      const day = new Date(moment.getTime() + 7 * 3600e3).toISOString().slice(0, 10)
      const kw = keyword(p.name)
      searches[day] = searches[day] || {}
      searches[day][kw] = (searches[day][kw] || 0) + 1
    }
    const r = await call('GET', `/products/${p.id}`, b.token)
    if (r.status >= 300) continue
    stats.views++
    viewed.push(p)
    if (!b.liked.has(p.id) && rand() < 0.1) {
      if ((await call('POST', `/buyer/likes/${p.id}`, b.token)).status < 300) { b.liked.add(p.id); stats.likes++ }
    }
  }
  const cart = []
  for (const p of viewed) {
    if (rand() < 0.28 && !cart.some(x => x.p.id === p.id)) {
      const qty = p.price < 100000 && rand() < 0.35 ? 2 + Math.floor(rand() * 2) : 1
      const r = await call('POST', '/cart', b.token, { productId: p.id, variantId: p.variant, quantity: qty })
      if (r.status < 300) { cart.push({ p, item: r.data.id }); stats.carts++ }
    }
  }
  if (cart.length) {
    if (rand() < 0.62) {
      const shops = {}
      for (const c of cart) (shops[c.p.shop] = shops[c.p.shop] || []).push(c.item)
      const r = await call('POST', '/orders/checkout', b.token, { shops: Object.values(shops).map(cartItemIds => ({ cartItemIds })), addressId: b.addressId, paymentMethod: 'COD' })
      if (r.status < 300) {
        for (const o of r.data.orders) {
          const order = { id: o.id, buyer: b, daysAgo, created: addMinutes(moment, 5 + rand() * 20) }
          b.orders.push(order)
          stats.orders++
          if (daysAgo >= 3 && rand() < 0.05) {
            if ((await call('PATCH', `/orders/${o.id}/cancel`, b.token, { reason: pick(['Đặt nhầm sản phẩm', 'Muốn đổi địa chỉ nhận hàng', 'Tìm được giá tốt hơn', 'Không còn nhu cầu']) })).status < 300) order.cancelled = true
          }
        }
      } else {
        stats.failed++
        if (stats.failed <= 5) log('   ! checkout: ' + JSON.stringify(r.data).slice(0, 200))
        for (const c of cart) await call('DELETE', `/cart/${c.item}`, b.token)
      }
    } else {
      stats.abandoned++
      // carts left a while ago are emptied again; the last few days stay in the cart
      if (daysAgo > 3) for (const c of cart) await call('DELETE', `/cart/${c.item}`, b.token)
    }
  }
  sessions.push({ buyer: b, moment, t0, t1: new Date(Date.now() + 1500) })
}

const t0 = Date.now()
for (let d = DAYS; d >= 0; d--) {
  const weekend = [0, 6].includes(new Date(Date.now() - d * 86400e3).getDay())
  const sale = d % 30 === 9   // a payday sale once a month
  const today = buyers.filter(b => d <= b.joined && (b.stops < 0 || d >= b.stops) && rand() < b.rate * (weekend ? 1.3 : 1) * (sale ? 2.2 : 1))
  for (let i = 0; i < today.length; i += 8) await Promise.all(today.slice(i, i + 8).map(b => session(b, d)))
  if (d % 10 === 0) log(`   còn ${d} ngày: ${stats.sessions} lượt ghé, ${stats.orders} đơn (${Math.round((Date.now() - t0) / 1000)}s)`)
}

// ---------- 3. move dates back, order states ----------
log('3/4 Chuyển ngày tháng về quá khứ...')
const stmts = [...sqlLogins]
for (const s of sessions) {
  const where = (col) => `user_id = ${s.buyer.id} and ${col} between ${local(s.t0)} and ${local(s.t1)}`
  const at = (min) => local(addMinutes(s.moment, min))
  stmts.push(`update view_history set viewed_at = ${at(1)} + (random() * interval '10 minutes') where ${where('viewed_at')};`)
  stmts.push(`update product_events set created_at = ${at(1)} + (random() * interval '10 minutes') where ${where('created_at')};`)
  stmts.push(`update product_likes set created_at = ${at(3)} + (random() * interval '8 minutes') where ${where('created_at')};`)
}
const allOrders = buyers.flatMap(b => b.orders)
for (const o of allOrders) {
  const created = o.created
  if (o.cancelled) {
    stmts.push(`update orders set created_at = ${local(created)}, cancelled_at = ${local(addMinutes(created, 60 + rand() * 120))} where id = ${o.id};`)
    continue
  }
  let state
  if (o.daysAgo === 0) state = 'PENDING'
  else if (o.daysAgo === 1) state = pick(['PENDING', 'CONFIRMED', 'CONFIRMED', 'SHIPPING'])
  else if (o.daysAgo === 2) state = pick(['CONFIRMED', 'SHIPPING', 'SHIPPING'])
  else state = 'DELIVERED'
  const confirmed = addMinutes(created, 60 + rand() * 300)
  const shipped = addMinutes(confirmed, 480 + rand() * 960)
  const delivered = addMinutes(shipped, 1440 + rand() * 2880)
  if (state === 'DELIVERED' && delivered > addMinutes(new Date(), -180)) state = 'SHIPPING'
  o.state = state
  o.delivered = delivered
  const set = [`created_at = ${local(created)}`, `status = '${state}'`]
  if (state !== 'PENDING') set.push(`confirmed_at = ${local(confirmed)}`)
  if (state === 'SHIPPING') set.push(`shipped_at = ${local(shipped < new Date() ? shipped : addMinutes(new Date(), -120 - rand() * 240))}`)
  if (state === 'DELIVERED') set.push(`packed_at = ${local(addMinutes(confirmed, 120))}`, `shipped_at = ${local(shipped)}`, `delivered_at = ${local(delivered)}`)
  stmts.push(`update orders set ${set.join(', ')} where id = ${o.id};`)
  if (state === 'DELIVERED') stmts.push(`update payments set status = 'PAID', paid_at = ${local(delivered)} where order_id = ${o.id};`)
}
for (let i = 0; i < stmts.length; i += 2000) psql(stmts.slice(i, i + 2000).join('\n'))
for (const b of buyers) psql(`update users set created_at = now() - interval '${b.joined + 1} days' where id = ${b.id};`)
// searches: the daily keyword table behind "Tìm kiếm hàng đầu"
try {
  const ins = []
  for (const [day, kws] of Object.entries(searches)) for (const [kw, n] of Object.entries(kws)) {
    ins.push(`insert into search_keyword_daily (day, keyword, count, display) values ('${day}', ${q(normKey(kw))}, ${n}, ${q(kw)})
  on conflict (day, keyword) do update set count = search_keyword_daily.count + ${n};`)
  }
  if (ins.length) psql(ins.join('\n'))
} catch (e) { log('   ! từ khóa tìm kiếm: ' + e.message.split('\n')[0]) }

// ---------- 4. reviews ----------
log('4/4 Đánh giá đơn đã giao...')
const MORE = {
  5: ['Sản phẩm giống mô tả, dùng rất ưng.', 'Lần đầu mua shop này mà hài lòng lắm.', 'Giá tốt hơn ngoài cửa hàng, hàng còn hạn dài.', 'Đóng gói kỹ, có cả màng bọc chống sốc.', 'Chất lượng tuyệt vời, 10 điểm.', 'Mua tặng mẹ, mẹ khen lắm.'],
  4: ['Hàng tốt, giao hơi lâu do cuối tuần.', 'Ổn trong tầm giá, sẽ mua lại.', 'Sản phẩm tốt nhưng hộp bị trầy nhẹ.'],
  3: ['Dùng tạm ổn, chưa thấy gì đặc biệt.', 'Hàng đúng nhưng giao chậm hơn dự kiến.'],
  2: ['Sản phẩm không như kỳ vọng.', 'Hộp bị móp, may là bên trong không sao.'],
  1: ['Giao thiếu hàng, đang chờ shop xử lý.']
}
const ratingOf = () => { const r = rand(); return r < 0.03 ? 1 : r < 0.07 ? 2 : r < 0.15 ? 3 : r < 0.4 ? 4 : 5 }
const reviewDates = []
const delivered = allOrders.filter(o => o.state === 'DELIVERED' && rand() < 0.5)
for (let i = 0; i < delivered.length; i += 8) {
  await Promise.all(delivered.slice(i, i + 8).map(async (o) => {
    const full = await call('GET', `/orders/${o.id}`, o.buyer.token)
    if (full.status >= 300) return
    for (const it of full.data.items || []) {
      const rating = ratingOf()
      const r = await call('POST', '/buyer/reviews', o.buyer.token, {
        orderItemId: it.id, rating, comment: rand() < 0.15 ? '' : pick([...(REVIEWS[rating] || []), ...MORE[rating]]),
        shopRating: Math.max(1, Math.min(5, rating + (rand() < 0.3 ? 1 : 0))), shippingRating: rand() < 0.7 ? 5 : 4
      })
      if (r.status < 300 && r.data?.id) reviewDates.push([r.data.id, addMinutes(o.delivered, 300 + rand() * 4000)])
    }
  }))
}
if (reviewDates.length) psql(reviewDates.map(([id, d]) => `update reviews set created_at = least(${local(d)}, now()::timestamp) where id = ${id};`).join('\n'))

let left
try { left = rows(`select count(*) from cart_items ci join users u on u.id = ci.user_id where u.email like '%@${DOMAIN}';`)[0]?.[0] } catch { /* other schema */ }
log(`
Xong trong ${Math.round((Date.now() - t0) / 1000)}s:
  ${buyers.length} người mua mô phỏng (buyer001..buyer${String(buyers.length).padStart(3, '0')}@${DOMAIN} / ${PASSWORD})
  ${stats.sessions} lượt ghé, ${stats.views} lượt xem, ${stats.likes} lượt thích, ${stats.carts} lần thêm vào giỏ, ${stats.abandoned} giỏ bỏ dở (${left ?? '?'} món còn trong giỏ)
  ${stats.orders} đơn hàng (${allOrders.filter(o => o.cancelled).length} đã hủy, ${allOrders.filter(o => o.state === 'DELIVERED').length} đã giao)${stats.failed ? `, ${stats.failed} lần đặt lỗi` : ''}
  ${reviewDates.length} đánh giá`)
