#!/usr/bin/env node
// Many more real products with real photos, across almost every Shoppi category, in 15 new shops.
//
//   node scripts/seed-open-products.mjs                 backend on http://localhost:8081
//   node scripts/seed-open-products.mjs --dry-run       only download and classify, print what would be posted
//   options: --api <url>  --admin <email> --admin-password <pw>  --per-kind <n> (default 18)  --per-category <n> (default 60)
//
// Where the products come from (free licences; each product description credits its source):
//  - groceries, cosmetics, household, pet food: Open Food Facts (Vietnam), Open Beauty Facts, Open Products Facts,
//    Open Pet Food Facts - products photographed by contributors: name, brand, quantity, barcode, front photo.
//    A keyword table (demo-data/open-products.mjs, RULES) turns them into a Vietnamese product name and a Shoppi
//    category; anything it does not recognise is left out, and so are tobacco, alcohol and medicines.
//  - cameras, consoles, instruments, toys, appliances, tools, vehicles, fashion, tech...: a list of well-known models
//    (MODELS) with a photo from Wikimedia Commons (author and licence kept).
//  - books: covers from Open Library (BOOKS).
// No source has prices: they are estimated Vietnamese retail prices (by kind and pack size).
// Every photo is downloaded and uploaded to Shoppi (/api/uploads). Safe to run again: existing names are skipped.
// Seller accounts: seller.<shop>@shoppi.open, password Demo@1234.
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { createHash } from 'node:crypto'
import { SHOPS, SHOP_OF_CATEGORY, EXCLUDE, RULES, MODELS, BOOKS } from './demo-data/open-products.mjs'

const args = process.argv.slice(2)
const opt = (name, def) => { const i = args.indexOf(name); return i >= 0 && args[i + 1] ? args[i + 1] : def }
const API = opt('--api', 'http://localhost:8081/api').replace(/\/$/, '')
const ADMIN = opt('--admin', 'admin@marketplace.local')
const ADMIN_PW = opt('--admin-password', 'Admin@123')
const DRY = args.includes('--dry-run')
const PER_KIND = Number(opt('--per-kind', 18))
const PER_CATEGORY = Number(opt('--per-category', 60))
const PASSWORD = 'Demo@1234'
const DOMAIN = 'shoppi.open'
const UA = 'ShoppiDemoSeed/1.0 (student project; open data import)'
const CACHE = path.join(os.tmpdir(), 'shoppi-open-cache')
fs.mkdirSync(CACHE, { recursive: true })
const log = (...m) => console.log(...m)
const sleep = (ms) => new Promise(r => setTimeout(r, ms))

// ---------- helpers ----------
const norm = (s) => String(s || '').normalize('NFD').replace(/[̀-ͯ]/g, '').replace(/[đĐ]/g, 'd').toLowerCase()
  .replace(/[^a-z0-9&+'-]+/g, ' ').replace(/\s+/g, ' ').trim()
const VIETNAMESE = /[ạảãầấậẩẫăằắặẳẵẹẻẽềếệểễịỉĩọỏõồốộổỗơờớợởỡụủũưừứựửữỳỵỷỹđ]/i
const hash = (s) => parseInt(createHash('md5').update(String(s)).digest('hex').slice(0, 8), 16) / 0xffffffff
const roundPrice = (v) => Math.max(5000, Math.round(v / 1000) * 1000)

async function getJson(url, cacheKey) {
  const file = path.join(CACHE, cacheKey.replace(/[^a-z0-9_.-]+/gi, '_') + '.json')
  if (fs.existsSync(file)) return JSON.parse(fs.readFileSync(file, 'utf8'))
  for (let i = 1; ; i++) {
    try {
      if (url.includes('wikimedia.org')) await sleep(1200)   // Wikimedia asks bots to go slowly (HTTP 429 otherwise)
      const r = await fetch(url, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(60000) })
      if (r.status === 429) { await sleep(20000 * i); throw new Error('HTTP 429') }
      if (!r.ok) throw new Error('HTTP ' + r.status)
      const j = await r.json()
      fs.writeFileSync(file, JSON.stringify(j))
      return j
    } catch (e) {
      if (i >= 5) { log(`   ! không tải được ${url.slice(0, 90)}: ${e.message}`); return null }
      await sleep(2000 * i)
    }
  }
}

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
  if (r.status >= 300) throw new Error(`${method} ${p} -> ${r.status} ${JSON.stringify(r.data).slice(0, 300)}`)
  return r.data
}

// Wikimedia answers 429 to parallel downloads: its photos are fetched one at a time, a little apart
let wikimediaQueue = Promise.resolve()
const politely = (url, fn) => {
  if (!url.includes('wikimedia.org')) return fn()
  const run = wikimediaQueue.then(() => sleep(1500)).then(fn)
  wikimediaQueue = run.catch(() => {})
  return run
}
async function copyImage(token, url) {
  // Wikimedia refuses scripted downloads of original files (429): take its 500px thumbnail instead
  const m = url.match(/^(https:\/\/upload\.wikimedia\.org\/wikipedia\/commons)\/(\w\/\w\w)\/([^/?]+)/)
  if (m) url = `${m[1]}/thumb/${m[2]}/${m[3]}/500px-${m[3]}`
  for (let i = 1; ; i++) {
    try {
      const r = await politely(url, () => fetch(url, { headers: { 'User-Agent': UA }, signal: AbortSignal.timeout(45000) }))
      if (r.status === 429) { await sleep(15000 * i); throw new Error('HTTP 429') }
      if (!r.ok) throw new Error('HTTP ' + r.status)
      const type = (r.headers.get('content-type') || 'image/jpeg').split(';')[0]
      if (!type.startsWith('image/')) throw new Error('không phải ảnh: ' + type)
      const bytes = Buffer.from(await r.arrayBuffer())
      if (bytes.length < 3000) throw new Error('ảnh quá nhỏ')
      const ext = { 'image/png': 'png', 'image/webp': 'webp' }[type] || 'jpg'
      const form = new FormData()
      form.append('file', new Blob([bytes], { type: ext === 'jpg' ? 'image/jpeg' : type }), `product.${ext}`)
      const up = await fetch(API + '/uploads', { method: 'POST', headers: { Authorization: `Bearer ${token}` }, body: form })
      if (up.status >= 300) throw new Error(`upload -> ${up.status} ${(await up.text()).slice(0, 150)}`)
      return (await up.json()).url
    } catch (e) {
      if (i >= 3) throw new Error(`ảnh ${url.slice(0, 80)}: ${e.message}`)
      await sleep(1500 * i)
    }
  }
}

async function pool(list, size, fn) {
  let next = 0
  await Promise.all(Array.from({ length: size }, async () => {
    while (next < list.length) { const i = next++; await fn(list[i], i) }
  }))
}

// ---------- 1. open product databases -> Vietnamese products ----------
const SOURCES = [
  { key: 'off', label: 'Open Food Facts', categories: [77, 78, 79, 80, 43, 48, 86], site: 'https://world.openfoodfacts.org', pages: 20,
    url: (p) => `https://search.openfoodfacts.org/search?q=countries:%22en:vietnam%22&page_size=100&page=${p}&fields=${FIELDS}`, list: (j) => j?.hits },
  { key: 'obf', label: 'Open Beauty Facts', categories: [20, 21, 22, 23, 45, 50, 43], site: 'https://world.openbeautyfacts.org', pages: 15,
    url: (p) => `https://world.openbeautyfacts.org/api/v2/search?fields=${FIELDS}&page_size=100&sort_by=unique_scans_n&page=${p}`, list: (j) => j?.products },
  { key: 'opf', label: 'Open Products Facts', categories: [16, 19, 90, 91, 92, 93, 49, 45, 50, 88, 20, 22], site: 'https://world.openproductsfacts.org', pages: 15,
    url: (p) => `https://world.openproductsfacts.org/api/v2/search?fields=${FIELDS}&page_size=100&sort_by=unique_scans_n&page=${p}`, list: (j) => j?.products },
  { key: 'opff', label: 'Open Pet Food Facts', categories: [86, 88], site: 'https://world.openpetfoodfacts.org', pages: 4,
    url: (p) => `https://world.openpetfoodfacts.org/api/v2/search?fields=${FIELDS}&page_size=100&sort_by=unique_scans_n&page=${p}`, list: (j) => j?.products }
]
var FIELDS = 'code,product_name,product_name_vi,product_name_en,brands,quantity,image_front_url,image_url,categories_tags'

function brandOf(x) {
  const raw = String(Array.isArray(x.brands) ? x.brands[0] : (x.brands || '').split(',')[0]).replace(/^[a-z]{2}:/i, '').replace(/-/g, ' ').trim()
  if (!/[a-z]{2}/i.test(raw)) return null
  const fix = raw === raw.toLowerCase() || raw === raw.toUpperCase()
  return fix ? raw.toLowerCase().replace(/(^|\s)\S/g, c => c.toUpperCase()) : raw
}
const tidy = (s) => {
  s = String(s).replace(/[|_]+/g, ' ').replace(/\s+/g, ' ').trim()
  if (s === s.toUpperCase() && /[A-ZĐ]{3}/.test(s)) s = s.toLowerCase()
  return s.charAt(0).toUpperCase() + s.slice(1)
}
function quantityOf(x) {
  const q = String(x.quantity || '').trim()
  return /^\d/.test(q) && q.length <= 22 && /\d\s*(g|gr|kg|mg|ml|cl|l|lit|oz|x|gói|viên|cái|pcs|pc|tablets|capsules|sachets|stuks|stück|lavages|feuilles)/i.test(q) ? q.replace(/\s+/g, ' ') : null
}
function grams(q) {
  const m = String(q).toLowerCase().match(/(\d+(?:[.,]\d+)?)\s*(kg|g|gr|gram|grammes?|mg|l|litre|liter|lit|cl|ml|oz)\b/)
  if (!m) return 0
  const n = parseFloat(m[1].replace(',', '.'))
  return n * ({ kg: 1000, l: 1000, litre: 1000, liter: 1000, lit: 1000, cl: 10, oz: 28, mg: 0.001 }[m[2]] || 1)
}
// a product code is not a name: "68YN5T", "7640154260160"
const looksLikeCode = (s) => /^\d{5,}$/.test(s.trim()) || s.split(/\s+/).some(t => /^(?=.*\d)(?=.*[a-z])[a-z0-9]{5,}$/i.test(t) && !/^\d+(ml|g|kg|cl|l|mg|gr)$/i.test(t))

function fromOpenData(x, source) {
  const raw = String(x.product_name_vi || x.product_name || x.product_name_en || '').trim()
  const image = x.image_front_url || x.image_url
  const brand = brandOf(x)
  if (!image || !brand || raw.length < 3 || !/[a-zà-ỹ]{3}/i.test(raw) || looksLikeCode(raw)) return null
  const text = ' ' + norm(`${raw} ${brand} ${(x.categories_tags || []).join(' ').replace(/[a-z]{2}:/g, ' ')}`) + ' '
  if (EXCLUDE.test(text)) return null
  const rule = RULES.find(([re, , cat]) => re.test(text) && source.categories.includes(cat))
  if (!rule) return null
  const [, kind, categoryId, base, ref] = rule
  const qty = quantityOf(x)
  let name
  if (VIETNAMESE.test(raw)) {
    name = tidy(raw.split(/\s+-\s+/).find(part => VIETNAMESE.test(part)) || raw)
    if (!norm(name).includes(norm(brand))) name += ' ' + brand
  } else {
    let rest = tidy(raw)
    for (const w of [brand, ...brand.split(' ').filter(w => w.length > 3)]) rest = rest.replace(new RegExp(w.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'), 'ig'), ' ')
    rest = rest.replace(/\s+/g, ' ').replace(/^[\s,:-]+|[\s,:-]+$/g, '')
    if (rest.length > 48) rest = rest.slice(0, 48).replace(/[\s,]+\S*$/, '')
    name = [kind, brand, rest].filter(Boolean).join(' ')
  }
  if (qty && !norm(name).replace(/\s/g, '').includes(norm(qty).replace(/\s/g, ''))) name += ' ' + qty
  name = name.replace(/\s+/g, ' ').trim().slice(0, 120)
  const g = grams(qty || '')
  const factor = ref && g ? Math.pow(Math.min(6, Math.max(0.25, g / ref)), 0.85) : 1
  const price = roundPrice(base * factor * (0.85 + hash(x.code || name) * 0.35))
  const lines = [`${name}.`, '', 'THÔNG TIN SẢN PHẨM', `- Thương hiệu: ${brand}`, `- Loại sản phẩm: ${kind}`]
  if (qty) lines.push(`- Quy cách: ${qty}`)
  if (x.code) lines.push(`- Mã vạch: ${x.code}`)
  lines.push('', 'CAM KẾT CỦA SHOP', '- Hình ảnh chụp sản phẩm thật, bao bì có thể thay đổi theo lô hàng',
    '- Đóng gói cẩn thận, đổi trả nếu sản phẩm lỗi hoặc giao sai', '',
    `Ảnh và thông tin sản phẩm: ${source.label} (${source.site}/product/${x.code}), giấy phép CC BY-SA / ODbL.`)
  return { source: source.key, kind, categoryId, shop: SHOP_OF_CATEGORY[categoryId], name, price, image, description: lines.join('\n'), returnDays: categoryId >= 76 && categoryId <= 80 ? 0 : 7, sku: `OF-${x.code || hash(name)}`.slice(0, 50) }
}

// ---------- 2. well-known models: one photo each from Wikimedia Commons ----------
const stripHtml = (s) => String(s || '').replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim()
const usedFiles = new Set()
async function commonsPhoto(query, must) {
  const url = 'https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search&gsrnamespace=6&gsrlimit=15' +
    `&gsrsearch=${encodeURIComponent('filetype:bitmap ' + query)}&prop=imageinfo&iiprop=url|extmetadata|mime|size&iiurlwidth=900`
  const j = await getJson(url, 'commons_' + query)
  const pages = Object.values(j?.query?.pages || {}).sort((a, b) => a.index - b.index)
  const words = must ? must.map(w => w.split('|').map(norm).join('|')) : norm(query).split(' ').filter(w => w.length >= 3)
  for (const p of pages) {
    const info = p.imageinfo?.[0]
    if (!info || !/jpeg|png/.test(info.mime) || info.width < 500 || usedFiles.has(p.title)) continue
    const title = ' ' + norm(p.title.replace(/^File:/, '').replace(/\.\w+$/, '').replace(/[_()]/g, ' ')) + ' '
    // photos of something else: a company building, a shop, an ad, a person, the inside of the product, an old one
    if (/\b(logo|map|diagram|chart|icon|screenshot|advert\w*|poster|stamp|drawing|sketch|patent|building|headquarters|store|shop|office|factory|fabri\w*|show|display|campaign|liquidation|werbung|price|innenleben|leiterbahn|motherboard|interior|disassembled|broken|counterfeit|imitation|mapillary|geograph|restaurant|oratory|school|cigar\w*|century|celestial|goldsmith|parade|beer|photograph|mercury|psf|servier|molten|melted|shark|no|vidmill|efta|concept|portrait|cbe|sir|museum|antique|geoffneter|ministore|vintage|hotel|queer|georgia|motogp|grand prix)\b/.test(title) ||
      /\b1[5-9]\d\d\b|efta\d/.test(title)) continue
    // every required word starts a word of the file name; 'a|b' = either
    if (!words.every(w => w.split('|').some(alt => title.includes(' ' + alt)))) continue
    const meta = info.extmetadata || {}
    usedFiles.add(p.title)
    return { image: info.thumburl || info.url, page: info.descriptionurl, author: stripHtml(meta.Artist?.value).slice(0, 120) || 'không rõ', license: stripHtml(meta.LicenseShortName?.value) || 'Wikimedia Commons' }
  }
  return null
}

// ---------- 3. books: covers from Open Library ----------
async function bookCover(title, author) {
  const j = await getJson(`https://openlibrary.org/search.json?title=${encodeURIComponent(title)}&author=${encodeURIComponent(author)}&fields=title,author_name,cover_i,first_publish_year,number_of_pages_median,key&limit=5`, `ol_${title}_${author}`)
  const d = (j?.docs || []).find(x => x.cover_i)
  return d ? { image: `https://covers.openlibrary.org/b/id/${d.cover_i}-L.jpg?default=false`, year: d.first_publish_year, pages: d.number_of_pages_median, key: d.key } : null
}

// ---------- plan ----------
log(`Shoppi: đăng sản phẩm thật từ nguồn dữ liệu mở -> ${DRY ? '(chạy thử, không đăng)' : API}`)
log('1/4 Tải và phân loại dữ liệu sản phẩm mở...')
const plan = []
const seen = new Set()
const perKind = {}, perCategory = {}
const add = (p) => {
  const k = norm(p.name)
  if (seen.has(k)) return false
  if (p.source !== 'model' && p.source !== 'book') {
    if ((perKind[p.kind] || 0) >= PER_KIND || (perCategory[p.categoryId] || 0) >= PER_CATEGORY) return false
    perKind[p.kind] = (perKind[p.kind] || 0) + 1
  }
  perCategory[p.categoryId] = (perCategory[p.categoryId] || 0) + 1
  seen.add(k)
  plan.push(p)
  return true
}
for (const s of SOURCES) {
  let n = 0, total = 0
  for (let page = 1; page <= s.pages; page++) {
    const list = s.list(await getJson(s.url(page), `${s.key}_${page}`))
    if (!list?.length) break
    total += list.length
    for (const x of list) { const p = fromOpenData(x, s); if (p && add(p)) n++ }
  }
  log(`   ${s.label}: ${total} sản phẩm nguồn -> nhận ${n}`)
}
let models = 0, missing = []
for (const [shop, categoryId, query, name, price, must] of MODELS) {
  const photo = await commonsPhoto(query, must)
  if (!photo) { missing.push(name); continue }
  const description = [`${name}.`, '', 'THÔNG TIN SẢN PHẨM', `- Tình trạng: mới 100%, nguyên hộp`, `- Bảo hành: ${price >= 1000000 ? '12 tháng' : '3 tháng'}`,
    '', 'CAM KẾT CỦA SHOP', '- Hàng đúng mô tả, kiểm tra hàng trước khi thanh toán', '- Đổi trả trong 7 ngày nếu lỗi do nhà sản xuất', '',
    `Ảnh minh họa: ${photo.author}, ${photo.license}, qua Wikimedia Commons (${photo.page}).`].join('\n')
  if (add({ source: 'model', kind: name, categoryId, shop, name, price, image: photo.image, description, returnDays: 7, sku: `WM-${Math.round(hash(name) * 1e8)}` })) models++
}
log(`   Wikimedia Commons: ${models}/${MODELS.length} mẫu sản phẩm có ảnh${missing.length ? ` (không tìm được ảnh: ${missing.length})` : ''}`)
let books = 0
for (const [title, author, vi, price] of BOOKS) {
  const c = await bookCover(title, author)
  if (!c) continue
  const name = `Sách ngoại văn - ${title}${vi ? ` (${vi})` : ''} - ${author}`.slice(0, 120)
  const description = [`${title} - tác giả ${author}${vi ? `. Bản tiếng Việt quen thuộc: "${vi}"` : ''}.`, '', 'THÔNG TIN SÁCH', `- Tác giả: ${author}`,
    '- Ngôn ngữ: ngoại văn (bản gốc)', c.year ? `- Xuất bản lần đầu: ${c.year}` : null, c.pages ? `- Số trang: khoảng ${c.pages}` : null, '- Bìa mềm, sách mới',
    '', 'Nhà sách bọc sách miễn phí, đóng gói chống móp góc.', '', `Ảnh bìa: Open Library (https://openlibrary.org${c.key}).`].filter(x => x !== null).join('\n')
  if (add({ source: 'book', kind: 'Sách', categoryId: 24, shop: 'sach', name, price, image: c.image, description, returnDays: 7, sku: `OL-${Math.round(hash(title) * 1e8)}` })) books++
}
log(`   Open Library: ${books}/${BOOKS.length} cuốn sách có ảnh bìa`)

const byCategory = {}
for (const p of plan) byCategory[p.categoryId] = (byCategory[p.categoryId] || 0) + 1
log(`   => ${plan.length} sản phẩm, ${Object.keys(byCategory).length} danh mục, ${new Set(plan.map(p => p.shop)).size} shop`)
if (DRY) {
  const out = path.join(CACHE, 'plan.json')
  fs.writeFileSync(out, JSON.stringify(plan, null, 1))
  log('   Theo danh mục: ' + Object.entries(byCategory).map(([c, n]) => `${c}:${n}`).join(' '))
  for (const p of plan.filter((_, i) => i % Math.max(1, Math.floor(plan.length / 60)) === 0)) log(`   - [${p.categoryId}] ${p.name} - ${p.price.toLocaleString('vi-VN')}đ`)
  if (missing.length) log('   Không có ảnh: ' + missing.join('; '))
  log(`   Toàn bộ kế hoạch: ${out}`)
  process.exit(0)
}

// ---------- 4. shops ----------
for (let i = 0; ; i++) {
  try { if ((await fetch(API + '/categories')).ok) break } catch { /* not up yet */ }
  if (i === 0) log('Đang chờ backend khởi động...')
  if (i > 180) throw new Error('Không kết nối được backend tại ' + API)
  await sleep(1000)
}
const admin = (await ok('POST', '/auth/login', null, { email: ADMIN, password: ADMIN_PW })).token
const settingsBefore = (await ok('GET', '/admin/settings', admin)).registerPerIp
const restoreLimit = async () => { if (settingsBefore < 200) await call('PUT', '/admin/settings', admin, { registerPerIp: settingsBefore }) }
if (settingsBefore < 200) await ok('PUT', '/admin/settings', admin, { registerPerIp: 1000 })
process.on('uncaughtException', async (e) => { await restoreLimit(); console.error(e); process.exit(1) })

log(`2/4 Tạo ${SHOPS.length} shop...`)
const shops = {}
try {
  for (const [si, s] of SHOPS.entries()) {
    if (!plan.some(p => p.shop === s.key)) continue
    const email = `seller.${s.key}@${DOMAIN}`
    const r = await call('POST', '/auth/register', null, { email, password: PASSWORD, fullName: `Chủ shop ${s.name}`, phone: `07${String(71000000 + si * 1234567).slice(0, 8)}` })
    if (r.status >= 300 && r.status !== 400 && r.status !== 409) throw new Error(`register ${email}: ${r.status} ${JSON.stringify(r.data)}`)
    let token = (await ok('POST', '/auth/login', null, { email, password: PASSWORD })).token
    let shop = await call('GET', '/seller/shop', token)
    if (shop.status >= 300) {
      const applied = await ok('POST', '/seller/apply', token, {
        name: s.name, description: s.description, pickupAddress: `${12 + si * 7} Đường Trần Hưng Đạo`, pickupPhone: `0909${String(300000 + si).slice(0, 6)}`,
        pickupDistrict: s.district, pickupWard: s.ward, province: s.province
      })
      token = applied.token || token
      shop = await call('GET', '/seller/shop', token)
    }
    if (shop.data.status && shop.data.status !== 'APPROVED') await ok('POST', `/admin/shops/${shop.data.id}/approve`, admin, {})
    token = (await ok('POST', '/auth/login', null, { email, password: PASSWORD })).token
    const existing = new Set((await ok('GET', '/seller/products', token)).map(p => p.name))
    shops[s.key] = { ...s, id: shop.data.id, token, existing }
    log(`   ${s.name}: đã có ${existing.size} sản phẩm`)
  }
} finally {
  await restoreLimit()
}

// ---------- 5. products ----------
log(`3/4 Đăng ${plan.length} sản phẩm (tải ảnh thật rồi đăng lên Shoppi)...`)
let created = 0, skipped = 0, failed = 0
const t0 = Date.now()
await pool(plan, 4, async (p, i) => {
  const shop = shops[p.shop]
  if (!shop) { failed++; return }
  if (shop.existing.has(p.name)) { skipped++; return }
  try {
    const url = await copyImage(shop.token, p.image)
    const discount = hash(p.sku + 'd')
    const body = {
      name: p.name, description: p.description.slice(0, 4000), price: p.price,
      originalPrice: discount < 0.35 ? roundPrice(p.price * (1.1 + discount * 0.5)) : null,
      categoryId: p.categoryId, imageUrls: [url], returnDays: p.returnDays, freeShipping: p.price >= 500000,
      sku: p.sku, stock: 40 + Math.round(hash(p.sku + 's') * 260)
    }
    const r = await ok('POST', '/seller/products', shop.token, body)
    if (r.moderationStatus && r.moderationStatus !== 'APPROVED') await call('POST', `/admin/products/${r.id}/approve`, admin, {})
    shop.existing.add(p.name)
    created++
    if (created % 25 === 0) log(`   ${created} sản phẩm... (${Math.round((Date.now() - t0) / 1000)}s)`)
  } catch (e) {
    failed++
    if (failed <= 15) log(`   LỖI ${p.name}: ${e.message}`)
  }
})

log(`4/4 Xong: đăng mới ${created} sản phẩm, ${skipped} đã có sẵn, ${failed} lỗi, trong ${Math.round((Date.now() - t0) / 1000)}s.`)
log(`Tài khoản người bán: seller.<${SHOPS.map(s => s.key).join('|')}>@${DOMAIN} / ${PASSWORD}`)
