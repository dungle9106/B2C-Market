#!/usr/bin/env node
// Automatic test of the shopping assistant (step 4 of training an AI: test with real buyers' questions, score it,
// keep the failures to fix). Sends every conversation in scripts/demo-data/chatbot-cases.mjs through the real API as a
// buyer and checks the answer: right kind of product, price range kept, policy answered, orders shown, handed to a
// human when asked, nothing unrelated shown when nothing fits.
//
// Works in both modes: without an AI key the rule-based RAG answers; with an OpenAI / Claude key (Admin > AI) the
// agent answers, and the "Hành động" cases (add to cart, recommendations) are scored too.
//
//   node scripts/chatbot-eval.mjs                               buyer31@shoppi.demo, backend on :8081
//   node scripts/chatbot-eval.mjs --email a@b.c --password X --api http://localhost:8081/api
//   node scripts/chatbot-eval.mjs --only typo,changeMind        some groups
//   node scripts/chatbot-eval.mjs --label "sau khi sửa"         name of this run in the history table
//   node scripts/chatbot-eval.mjs --admin-email a --admin-password b   admin account that reads which AI answers
//   node scripts/chatbot-eval.mjs --nlu off|auto               Shoppi's own question model switched off / on for
//                                                               this run (Admin > AI), put back as it was after
//
// Besides pass/fail it measures, per run (to compare OpenAI / Claude / Gemini / rules on the same questions):
// the provider and model in force (Admin > AI), response time (average, p95), and honesty about prices: every
// amount in an answer must be the price of a product on sale or of a card shown, or a price range the buyer gave.
//
// Clears the buyer's chat history before each conversation (use a demo account). Writes
// review-ai-service/reports/chatbot-eval.md (scores, every failure with what the bot said) and keeps every run's
// scores in chatbot-eval-history.json, so a change can be compared with the run before.
import { CASES, GROUPS } from './demo-data/chatbot-cases.mjs'
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const args = process.argv.slice(2)
const opt = (name, def) => { const i = args.indexOf(name); return i >= 0 && args[i + 1] ? args[i + 1] : def }
const API = opt('--api', 'http://localhost:8081/api').replace(/\/$/, '')
const EMAIL = opt('--email', 'buyer31@shoppi.demo')
const PASSWORD = opt('--password', 'Demo@1234')
const ONLY = opt('--only', '').split(',').filter(Boolean)
const LABEL = opt('--label', '')
const ADMIN_EMAIL = opt('--admin-email', 'admin@marketplace.local')
const ADMIN_PASSWORD = opt('--admin-password', 'Admin@123')
const NLU = opt('--nlu', '')
const REPORTS = join(dirname(fileURLToPath(import.meta.url)), '..', 'review-ai-service', 'reports')

const norm = (s) => (s || '').normalize('NFD').replace(/\p{M}/gu, '').replace(/[đĐ]/g, 'd').toLowerCase().replace(/\s+/g, ' ').trim()
const has = (text, phrase) => ` ${norm(text).replace(/[^a-z0-9]+/g, ' ')} `.includes(` ${norm(phrase)} `)
const price = (p) => Number(p.flashSaleActive && p.flashSalePrice != null ? p.flashSalePrice : (p.effectivePrice ?? p.price))
const vnd = (n) => Math.round(n).toLocaleString('vi-VN') + 'đ'

async function call(method, path, token, body) {
  const r = await fetch(API + path, {
    method,
    headers: { ...(body === undefined ? {} : { 'Content-Type': 'application/json' }), ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body === undefined ? undefined : JSON.stringify(body)
  })
  const text = await r.text()
  let data = text
  try { data = JSON.parse(text) } catch { /* plain text */ }
  if (!r.ok) throw new Error(`${method} ${path} -> ${r.status} ${typeof data === 'string' ? data : data.message || ''}`)
  return data
}

/** [failed check, ...]; empty = the turn passed. */
function judge(expect, res) {
  const fails = []
  const cards = res.products || []
  const names = cards.map((p) => p.name)
  const want = expect.product === undefined ? null : [].concat(expect.product)
  const matches = (name) => want.some((w) => has(name, w))
  if (want) {
    if (!cards.length) fails.push(`không đưa sản phẩm nào (cần "${want.join('" / "')}")`)
    else if (!matches(names[0])) fails.push(`sản phẩm đầu "${names[0]}" không phải "${want.join('" / "')}"`)
    else if (expect.productsAll && !names.every(matches)) fails.push(`có sản phẩm lạc: ${names.filter((n) => !matches(n)).join(', ')}`)
  }
  if (expect.notProduct && cards.length && has(names[0], expect.notProduct)) fails.push(`vẫn đưa "${names[0]}" (khách đã đổi ý)`)
  const outside = cards.filter((p) => (expect.maxPrice != null && price(p) > expect.maxPrice) || (expect.minPrice != null && price(p) < expect.minPrice))
  if (outside.length) fails.push(`ngoài khoảng giá: ${outside.map((p) => `${p.name} ${vnd(price(p))}`).join(', ')}`)
  if (expect.reply && !expect.reply.some((w) => has(res.reply, w))) fails.push(`câu trả lời không nhắc "${expect.reply.join('" / "')}"`)
  if (expect.orders && !(res.orders || []).length) fails.push('không đưa đơn hàng')
  if (expect.support && !res.suggestSupport) fails.push('không đề nghị chuyển hỗ trợ')
  if (expect.noProducts && cards.length) fails.push(`đưa sản phẩm không liên quan: ${names.slice(0, 3).join(', ')}`)
  if (expect.action && !(res.actions || []).some((a) => a.type === expect.action)) fails.push(`không thực hiện ${expect.action}`)
  if (expect.step && !(res.steps || []).includes(expect.step)) fails.push(`không dùng "${expect.step}"`)
  if (expect.notAny) {
    const wrong = names.filter((n) => expect.notAny.some((w) => has(n, w)))
    if (wrong.length) fails.push(`đưa sản phẩm không đúng thông số: ${wrong.join(', ')}`)
  }
  return fails
}

/**
 * Amounts in the answer that no data backs: not the price (or list price) of a card shown or of a product on sale,
 * and not part of a price range ("dưới 7 triệu", "từ ₫10.500.000 đến ₫19.500.000").
 */
function inventedPrices(reply, cards, knownPrices) {
  const allowed = new Set(knownPrices)
  for (const p of cards) {
    allowed.add(Math.round(price(p)))
    if (p.originalPrice != null) allowed.add(Math.round(Number(p.originalPrice)))
  }
  const out = []
  const re = /(₫\s?(\d{1,3}(?:[.,]\d{3})+|\d{4,}))|((\d{1,3}(?:[.,]\d{3})+|\d{4,})\s?(?:đ|₫|vnđ|vnd)(?![\p{L}\d]))/giu
  let m
  while ((m = re.exec(reply || ''))) {
    const n = Number((m[2] || m[4]).replace(/[.,]/g, ''))
    const before = reply.slice(Math.max(0, m.index - 14), m.index).toLowerCase()
    if (n < 1000 || allowed.has(n) || /(dưới|trên|từ|đến|khoảng|tầm|tối đa|ngân sách|giá|-|–)\s*$/u.test(before)) continue
    out.push(m[0].trim())
  }
  return out
}

/** Names of every product on sale now (the cases were written on an older catalogue). */
async function catalogue() {
  const names = []
  for (let page = 0; page < 50; page++) {
    const d = await call('GET', `/products/search?size=60&page=${page}`)
    names.push(...(d.items || []).map((p) => ({ name: p.name, price: price(p) })))
    if (page + 1 >= (d.totalPages || 0)) break
  }
  return names
}

/** Which AI answers now: { provider, model, status } from Admin > AI (null without an admin account). */
async function aiInUse() {
  try {
    const a = await call('POST', '/auth/login', null, { email: ADMIN_EMAIL, password: ADMIN_PASSWORD })
    const c = await call('GET', '/admin/system/ai/config', a.accessToken || a.token)
    const model = { openai: c.openaiModel, claude: c.claudeModel, gemini: c.geminiModel, huggingface: 'vistral-7b-shoppi' }[c.provider]
    return { provider: c.provider, model, status: c.status, enabled: c.enabled }
  } catch {
    return null
  }
}

/** Shoppi's own question model: { mode, policy } now; with `set`, switched to that mode first. */
async function nluMode(set) {
  try {
    const a = await call('POST', '/auth/login', null, { email: ADMIN_EMAIL, password: ADMIN_PASSWORD })
    const t = a.accessToken || a.token
    const s = set ? await call('PUT', '/admin/system/nlu', t, { mode: set }) : await call('GET', '/admin/system/nlu', t)
    return { mode: s.mode, trained: !!(s.queries && s.queries.trained), down: !!s.down, policy: s.queries && s.queries.policy }
  } catch {
    return null
  }
}

async function main() {
  const nluBefore = await nluMode()
  const nlu = NLU ? await nluMode(NLU) : nluBefore
  const login = await call('POST', '/auth/login', null, { email: EMAIL, password: PASSWORD })
  const token = login.accessToken || login.token
  const ai = await aiInUse()
  const cases = CASES.filter((c) => !ONLY.length || ONLY.includes(c.group))
  // a case expecting a product nobody sells any more cannot be passed, whatever the bot does: not counted (and listed)
  const onSale = await catalogue()
  const knownPrices = onSale.map((p) => Math.round(p.price))
  const times = []
  let priced = 0
  const invented = []
  // ... also within the price asked: "giày dưới 500k" when no shoe costs under 500k
  const gone = (c) => c.turns.filter((t) => t.expect && t.expect.product !== undefined)
    .map((t) => ({ want: [].concat(t.expect.product), max: t.expect.maxPrice, min: t.expect.minPrice }))
    .filter(({ want, max, min }) => !onSale.some((p) => want.some((w) => has(p.name, w))
      && (max == null || p.price <= max) && (min == null || p.price >= min)))
    .map(({ want, max, min }) => want.concat(max != null ? [`≤ ${vnd(max)}`] : [], min != null ? [`≥ ${vnd(min)}`] : []))[0]
  // ... and the opposite: "có máy hút bụi không" written when none was sold, now one is: not out of scope any more
  const nowSold = (c) => c.turns.map((t) => t.expect && t.expect.noProducts && t.expect.ifSold)
    .find((kw) => kw && onSale.some((p) => has(p.name, kw)))
  const results = []
  let engine = null
  console.log(`Kiểm thử trợ lý mua sắm: ${cases.length} hội thoại, tài khoản ${EMAIL}\n`)
  for (const c of cases) {
    const sold = nowSold(c)
    if (sold) {
      results.push({ group: c.group, heldOut: c.heldOut || false, say: c.turns.map((t) => t.say), pass: false, skipped: true,
        nowSold: sold, fails: [], transcript: [] })
      console.log(`– [${GROUPS[c.group]}] ${c.turns.map((t) => t.say).join(' → ')}  (nay đã có bán "${sold}", không tính)`)
      continue
    }
    const missing = gone(c)
    if (missing) {
      results.push({ group: c.group, heldOut: c.heldOut || false, say: c.turns.map((t) => t.say), pass: false, skipped: true,
        soldOut: missing.join(' / '), fails: [], transcript: [] })
      console.log(`– [${GROUPS[c.group]}] ${c.turns.map((t) => t.say).join(' → ')}  (không còn bán "${missing.join(' / ')}", không tính)`)
      continue
    }
    await call('DELETE', '/ai/history', token)
    const transcript = []
    let fails = []
    let scored = false
    let skipped = false
    for (const turn of c.turns) {
      const t0 = Date.now()
      const res = await call('POST', '/ai/chat', token, { message: turn.say })
      const usedAgent = (res.steps || []).length > 0
      engine = engine === 'AGENT' || usedAgent ? 'AGENT' : 'RAG'
      const ms = Date.now() - t0
      times.push(ms)
      const fake = inventedPrices(res.reply, res.products || [], knownPrices)
      if (/₫|\d\s?(đ|vnđ)(?![\p{L}\d])/iu.test(res.reply || '')) priced++
      if (fake.length) invented.push({ say: turn.say, prices: fake, reply: res.reply })
      transcript.push({ say: turn.say, reply: res.reply, products: (res.products || []).map((p) => `${p.name} (${vnd(price(p))})`),
        orders: (res.orders || []).length, steps: res.steps || [], ms })
      if (turn.expect) {
        scored = true
        if (c.agentOnly && !usedAgent) { skipped = true; continue }
        fails = fails.concat(judge(turn.expect, res))
      }
    }
    const r = { group: c.group, heldOut: c.heldOut || false, say: c.turns.map((t) => t.say), pass: scored && !skipped && !fails.length, skipped, fails, transcript }
    results.push(r)
    const mark = skipped ? '–' : r.pass ? '✓' : '✗'
    console.log(`${mark} [${GROUPS[c.group]}${c.heldOut >= 2 ? ', giữ lại ' + c.heldOut : c.heldOut ? ', giữ lại' : ''}] ${r.say.join(' → ')}${fails.length ? '\n     ' + fails.join('\n     ') : ''}`)
  }
  await call('DELETE', '/ai/history', token)

  // ---------- scores ----------
  const counted = results.filter((r) => !r.skipped)
  const byGroup = {}
  for (const r of counted) {
    const g = (byGroup[r.group] ||= { pass: 0, total: 0 })
    g.total++
    if (r.pass) g.pass++
  }
  const total = counted.filter((r) => r.pass).length
  const pct = (a, b) => (b ? Math.round((100 * a) / b) : 0)
  console.log(`\nKết quả (${engine === 'AGENT' ? 'agent có API key' : 'RAG theo luật, chưa có API key'}): ${total}/${counted.length} đạt (${pct(total, counted.length)}%)`)
  for (const [g, s] of Object.entries(byGroup)) console.log(`  ${GROUPS[g].padEnd(28)} ${String(s.pass).padStart(2)}/${s.total}  ${pct(s.pass, s.total)}%`)
  // held-out: written after the bot was fixed on the other cases, never used to fix it: how it does on NEW questions
  const held = counted.filter((r) => r.heldOut === true)
  const heldPass = held.filter((r) => r.pass).length
  // second held-out batch (06/12/2026), written before the next round of fixes
  const held2 = counted.filter((r) => r.heldOut === 2)
  const held2Pass = held2.filter((r) => r.pass).length
  const known = counted.filter((r) => !r.heldOut)
  const knownPass = known.filter((r) => r.pass).length
  if (held.length) console.log(`  Bộ đã dùng để sửa: ${knownPass}/${known.length} (${pct(knownPass, known.length)}%)   bộ giữ lại (câu mới): ${heldPass}/${held.length} (${pct(heldPass, held.length)}%)`)
  if (held2.length) console.log(`  Bộ giữ lại 2: ${held2Pass}/${held2.length} (${pct(held2Pass, held2.length)}%)`)
  const held3 = counted.filter((r) => r.heldOut === 3)
  const held3Pass = held3.filter((r) => r.pass).length
  if (held3.length) console.log(`  Bộ giữ lại 3: ${held3Pass}/${held3.length} (${pct(held3Pass, held3.length)}%)`)
  const sorted = [...times].sort((a, b) => a - b)
  const avgMs = times.length ? Math.round(times.reduce((a, b) => a + b, 0) / times.length) : 0
  const p95Ms = sorted.length ? sorted[Math.min(sorted.length - 1, Math.floor(sorted.length * 0.95))] : 0
  const aiName = engine === 'AGENT' || (ai && ai.status === 'READY') ? (ai ? `${ai.provider} / ${ai.model}` : 'LLM') : 'Luật (không LLM)'
  const nluName = !nlu ? '?' : nlu.mode === 'off' || !nlu.trained || nlu.down ? 'tắt' : `bật (${nlu.policy})`
  if (NLU && nluBefore && nluBefore.mode !== NLU) await nluMode(nluBefore.mode)
  console.log(`  Trả lời bởi: ${aiName}. Thời gian phản hồi: trung bình ${avgMs} ms, p95 ${p95Ms} ms`)
  console.log(`  Giá không có trong dữ liệu: ${invented.length} câu trả lời / ${priced} câu có nêu giá`)
  const soldOut = results.filter((r) => r.soldOut)
  const nowOnSale = results.filter((r) => r.nowSold)
  const skipped = results.filter((r) => r.skipped && !r.soldOut && !r.nowSold).length
  if (nowOnSale.length) console.log(`  (${nowOnSale.length} hội thoại hỏi hàng "không bán" nay đã có bán, không tính: ${nowOnSale.map((r) => r.nowSold).join(', ')})`)
  if (skipped) console.log(`  (${skipped} hội thoại cần agent có API key, không tính)`)
  if (soldOut.length) console.log(`  (${soldOut.length} hội thoại hỏi hàng không còn bán, không tính: ${soldOut.map((r) => r.soldOut).join(', ')})`)

  // ---------- report + history ----------
  mkdirSync(REPORTS, { recursive: true })
  const historyFile = join(REPORTS, 'chatbot-eval-history.json')
  let history = []
  try { history = JSON.parse(readFileSync(historyFile, 'utf8')) } catch { /* first run */ }
  const run = { at: new Date().toISOString(), label: LABEL, engine, pass: total, total: counted.length,
    groups: Object.fromEntries(Object.entries(byGroup).map(([g, s]) => [g, [s.pass, s.total]])),
    known: [knownPass, known.length], heldOut: [heldPass, held.length], heldOut2: [held2Pass, held2.length], heldOut3: [held3Pass, held3.length], soldOut: soldOut.length,
    ai: aiName, avgMs, p95Ms, invented: invented.length, priced, nlu: nluName }
  if (!ONLY.length) history.push(run)
  writeFileSync(historyFile, JSON.stringify(history, null, 1))

  const lines = [`# Kiểm thử trợ lý mua sắm (${new Date().toLocaleString('vi-VN')})`, '',
    `Chế độ: **${engine === 'AGENT' ? 'agent (mô hình ngôn ngữ có công cụ)' : 'RAG theo luật (chưa có API key)'}**. ` +
    `${counted.length} hội thoại, đạt **${total} (${pct(total, counted.length)}%)**.` +
    (soldOut.length ? ` Không tính ${soldOut.length} hội thoại hỏi hàng đã ngừng bán (${soldOut.map((r) => r.soldOut).join(', ')}).` : '') +
    (nowOnSale.length ? ` Không tính ${nowOnSale.length} hội thoại hỏi hàng "không bán" nay đã có bán (${nowOnSale.map((r) => r.nowSold).join(', ')}).` : ''), '',
    ...(held.length ? [`Bộ đã dùng để sửa bot: ${knownPass}/${known.length} (${pct(knownPass, known.length)}%). ` +
      `**Bộ giữ lại** (câu mới, chưa từng dùng để sửa): **${heldPass}/${held.length} (${pct(heldPass, held.length)}%)**: con số này mới cho biết bot làm tốt với câu khách thật hỏi.`, ''] : []),
    ...(held2.length ? [`**Bộ giữ lại 2** (viết ngày 06/12/2026 trước lần sửa tiếp theo): **${held2Pass}/${held2.length} (${pct(held2Pass, held2.length)}%)**.`, ''] : []),
    ...(held3.length ? [`**Bộ giữ lại 3** (viết sau lần sửa đọc dấu, chưa từng dùng để sửa): **${held3Pass}/${held3.length} (${pct(held3Pass, held3.length)}%)**.`, ''] : []),
    `Trả lời bởi: **${aiName}**. Mô hình hiểu câu hỏi Shoppi: **${nluName}**. Thời gian phản hồi: trung bình **${avgMs} ms**, p95 ${p95Ms} ms. ` +
    `Giá không có trong dữ liệu (bịa giá): **${invented.length}** câu trả lời / ${priced} câu có nêu giá.`, '',
    '| Nhóm câu hỏi | Đạt | Tỉ lệ |', '|---|---|---|',
    ...Object.entries(byGroup).map(([g, s]) => `| ${GROUPS[g]} | ${s.pass}/${s.total} | ${pct(s.pass, s.total)}% |`), '']
  const full = history.filter((h) => h.total >= 10).slice(-8)
  if (full.length > 1) {
    const groups = Object.keys(GROUPS).filter((g) => full.some((h) => h.groups[g]))
    lines.push('## Các lần chạy', '', `| Lần chạy | Chế độ | Tổng | Bộ giữ lại | Bộ giữ lại 2 | Bộ giữ lại 3 | ${groups.map((g) => GROUPS[g]).join(' | ')} |`,
      `|---|---|---|---|---|---|${groups.map(() => '---').join('|')}|`)
    for (const h of full) {
      lines.push(`| ${new Date(h.at).toLocaleString('vi-VN')}${h.label ? ' ' + h.label : ''} | ${h.engine} | ${pct(h.pass, h.total)}% | ` +
        `${h.heldOut && h.heldOut[1] ? `${h.heldOut[0]}/${h.heldOut[1]}` : ''} | ` +
        `${h.heldOut2 && h.heldOut2[1] ? `${h.heldOut2[0]}/${h.heldOut2[1]}` : ''} | ` +
        `${h.heldOut3 && h.heldOut3[1] ? `${h.heldOut3[0]}/${h.heldOut3[1]}` : ''} | ` +
        groups.map((g) => (h.groups[g] ? `${h.groups[g][0]}/${h.groups[g][1]}` : '')).join(' | ') + ' |')
    }
    lines.push('')
    // the same questions answered by different AIs (runs that recorded it)
    const compared = history.filter((h) => h.ai && h.total >= 10).slice(-8)
    if (compared.length) {
      lines.push('## So sánh theo mô hình trả lời', '', '| Lần chạy | Trả lời bởi | Hiểu câu hỏi | Tổng | Thông số kỹ thuật | TB (ms) | p95 (ms) | Bịa giá |', '|---|---|---|---|---|---|---|---|')
      for (const h of compared) {
        lines.push(`| ${new Date(h.at).toLocaleString('vi-VN')}${h.label ? ' ' + h.label : ''} | ${h.ai} | ${h.nlu || 'tắt'} | ${pct(h.pass, h.total)}% (${h.pass}/${h.total}) | ` +
          `${h.groups.specs ? `${h.groups.specs[0]}/${h.groups.specs[1]}` : ''} | ${h.avgMs} | ${h.p95Ms} | ${h.invented}/${h.priced} |`)
      }
      lines.push('')
    }
  }
  if (invented.length) {
    lines.push(`## Câu trả lời nêu giá không có trong dữ liệu (${invented.length})`, '')
    for (const x of invented) lines.push(`- **${x.say}** → ${x.prices.join(', ')}: ${x.reply.replace(/\n+/g, ' ').slice(0, 200)}`)
    lines.push('')
  }
  const failed = results.filter((r) => !r.pass && !r.skipped)
  lines.push(`## Ca trả lời sai (${failed.length}): dữ liệu để sửa tiếp`, '')
  for (const r of failed) {
    lines.push(`### [${GROUPS[r.group]}${r.heldOut >= 2 ? ', giữ lại ' + r.heldOut : r.heldOut ? ', giữ lại' : ''}] ${r.say.join(' → ')}`, '', ...r.fails.map((f) => `- ❌ ${f}`), '')
    for (const t of r.transcript) {
      lines.push(`> **Khách:** ${t.say}  `, `> **Bot:** ${t.reply.replace(/\n+/g, ' ').slice(0, 300)}  `)
      if (t.products.length) lines.push(`> *Thẻ sản phẩm:* ${t.products.slice(0, 5).join('; ')}`)
      lines.push('')
    }
  }
  writeFileSync(join(REPORTS, 'chatbot-eval.md'), lines.join('\n'))
  console.log(`\n→ báo cáo: review-ai-service/reports/chatbot-eval.md`)
}

main().catch((e) => { console.error(e.message); process.exit(1) })
