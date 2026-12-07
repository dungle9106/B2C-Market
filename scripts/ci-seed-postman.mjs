#!/usr/bin/env node
// Data for the Postman suite (docs/postman/Shoppi-KiemThu.postman_collection.json) on an empty database (CI):
// two buyers with an address, one approved seller with one product on sale. Writes a Postman environment file with
// their e-mails, read by Newman (-e). The backend must run with APP_CAPTCHA_ENABLED=false (sign-ups go through the API).
//
//   node scripts/ci-seed-postman.mjs [--api http://localhost:8081/api] [--out ci-postman-env.json]
import { writeFileSync } from 'node:fs'

const args = process.argv.slice(2)
const opt = (name, def) => { const i = args.indexOf(name); return i >= 0 && args[i + 1] ? args[i + 1] : def }
const API = opt('--api', 'http://localhost:8081/api').replace(/\/$/, '')
const OUT = opt('--out', 'ci-postman-env.json')
const ADMIN = { email: 'admin@marketplace.local', password: 'Admin@123' }
const PASSWORD = 'Demo@1234'   // the suite's {{demoPassword}}
const RUN = Date.now().toString(36)

async function call(method, path, token, body) {
  const r = await fetch(API + path, {
    method,
    headers: { ...(body === undefined ? {} : { 'Content-Type': 'application/json' }), ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await r.text()
  let data = text
  try { data = JSON.parse(text) } catch { /* plain text */ }
  if (r.status >= 300) throw new Error(`${method} ${path} -> ${r.status} ${text.slice(0, 300)}`)
  return data
}

// the backend answers before its first-run setup has created the admin: try for a while
let admin
for (let i = 0; !admin; i++) {
  try { admin = (await call('POST', '/auth/login', null, ADMIN)).token } catch (e) {
    if (i > 60) throw e
    await new Promise(r => setTimeout(r, 1000))
  }
}

// a few sign-ups from one address in 10 minutes: raise the anti-spam limit meanwhile, then put it back
const limit = (await call('GET', '/admin/settings', admin)).registerPerIp
await call('PUT', '/admin/settings', admin, { registerPerIp: 1000 })
try {
  async function account(tag) {
    const email = `ci-${tag}-${RUN}@test.local`
    await call('POST', '/auth/register', null, { email, password: PASSWORD, fullName: `CI ${tag}`, phone: '0912345678' })
    return { email, token: (await call('POST', '/auth/login', null, { email, password: PASSWORD })).token }
  }
  const address = { recipientName: 'CI Buyer', phone: '0912345678', addressLine: '1 Lê Lợi', ward: 'Bến Nghé', district: 'Quận 1', province: 'TP. Hồ Chí Minh' }
  const buyer = await account('buyer')
  const buyer2 = await account('buyer2')
  for (const b of [buyer, buyer2]) await call('POST', '/buyer/addresses', b.token, address)

  const seller = await account('seller')
  const applied = await call('POST', '/seller/apply', seller.token, { name: `Shop CI ${RUN}`, description: 'Shop dùng cho kiểm thử tự động', pickupAddress: '1 Lê Lợi', pickupPhone: '0900000000', pickupDistrict: 'Quận 1', pickupWard: 'Bến Nghé', province: 'TP. Hồ Chí Minh' })
  seller.token = applied.token || seller.token
  const shop = await call('GET', '/seller/shop', seller.token)
  if (shop.status && shop.status !== 'APPROVED') await call('POST', `/admin/shops/${shop.id}/approve`, admin, {})
  // the seller's token now carries the SELLER role
  seller.token = (await call('POST', '/auth/login', null, { email: seller.email, password: PASSWORD })).token

  const categories = (await call('GET', '/categories')).flatMap(c => [c, ...(c.children || [])])
  const p = await call('POST', '/seller/products', seller.token, {
    name: `Thạch rau câu trái cây kiểm thử ${RUN}`, description: 'Sản phẩm dùng cho kiểm thử API tự động, mô tả đủ dài để được đăng bán.',
    price: 25000, stock: 500, categoryId: categories[0].id, imageUrls: ['/uploads/test.jpg'], returnDays: 7
  })
  if (p.moderationStatus && p.moderationStatus !== 'APPROVED') await call('POST', `/admin/products/${p.id}/approve`, admin, {})

  const values = { buyerEmail: buyer.email, buyer2Email: buyer2.email, sellerEmail: seller.email, demoPassword: PASSWORD,
    adminEmail: ADMIN.email, adminPassword: ADMIN.password, baseUrl: API }
  writeFileSync(OUT, JSON.stringify({ name: 'CI', values: Object.entries(values).map(([key, value]) => ({ key, value, enabled: true })) }, null, 2))
  console.log(`Seeded: ${buyer.email}, ${buyer2.email}, ${seller.email} (shop ${shop.id}, product ${p.id}) -> ${OUT}`)
} finally {
  await call('PUT', '/admin/settings', admin, { registerPerIp: limit })
}
