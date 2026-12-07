// System screens of the Shoppi Admin app, the same API as the web console:
//  - AdminAiScreen: AI provider switch, connection test, this month's usage, Shoppi's own NLU models (PERM_SETTINGS)
//  - AdminBroadcastScreen: a notification (and optionally an email) to every buyer / seller (PERM_BROADCAST)
//  - AdminGatewaysScreen: VNPay / MoMo / ZaloPay / GHN / GHTK / SMTP status, connection tests, a test email (PERM_SETTINGS)
// API keys are not shown or entered here: they stay on the web console.
import React, { useState } from 'react'
import { Alert, RefreshControl, ScrollView, Switch, Text, View } from 'react-native'
import { get, post, put, errorText } from '../api'
import { formatDateTime, formatVnd } from '../format'
import { Button, C, Chip, Empty, Field, Loading, Row, Section, Select, Stat, styles, useLoad } from '../ui'

const PROVIDERS = [
  { value: 'openai', label: 'OpenAI (GPT)' },
  { value: 'claude', label: 'Anthropic Claude' },
  { value: 'gemini', label: 'Google Gemini' },
  { value: 'huggingface', label: 'Mô hình riêng (Hugging Face)' }
]
const MODEL_FIELD = { openai: 'openaiModel', claude: 'claudeModel', gemini: 'geminiModel' }
const KEY_FIELD = { openai: 'openaiKey', claude: 'claudeKey', gemini: 'geminiKey', huggingface: 'hfToken' }

const pad = (n) => String(n).padStart(2, '0')
const day = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
const pct = (v) => (v == null ? '—' : `${Math.round(v * 1000) / 10}`)

export function AdminAiScreen() {
  const { data, error, reload, refreshing, refresh } = useLoad(async () => {
    const now = new Date()
    const [config, usage, nlu, shopAi] = await Promise.all([
      get('/admin/system/ai/config'),
      get('/admin/system/ai/usage', { from: day(new Date(now.getFullYear(), now.getMonth(), 1)), to: day(now) }).catch(() => null),
      get('/admin/system/nlu').catch(() => null),
      get('/admin/system/ai/shop-chat').catch(() => null)
    ])
    return { config, usage, nlu, shopAi }
  })
  const [busy, setBusy] = useState(false)
  const [test, setTest] = useState(null)
  if (!data) return error ? <Empty error={error} onRetry={reload} /> : <Loading />
  const { config: c, usage, nlu, shopAi } = data
  const ready = c.status === 'READY'
  const model = MODEL_FIELD[c.provider] ? c[MODEL_FIELD[c.provider]] : 'Mô hình riêng'
  const keySource = c[KEY_FIELD[c.provider]]?.source

  async function save(body) {
    setBusy(true)
    try {
      await put('/admin/system/ai/config', body)
      setTest(null)
      await reload()
    } catch (e) {
      Alert.alert('Không lưu được', errorText(e))
    } finally {
      setBusy(false)
    }
  }
  async function runTest() {
    setBusy(true)
    try {
      setTest(await post('/admin/system/ai/test'))
    } catch (e) {
      setTest({ ok: false, message: errorText(e) })
    } finally {
      setBusy(false)
    }
  }
  async function setMode(mode) {
    try {
      await put('/admin/system/nlu', { mode })
      await reload()
    } catch (e) {
      Alert.alert('Không lưu được', errorText(e))
    }
  }

  // the shops' chat AI assistant, for every shop at once (each shop can still switch its own off)
  function applyShopAi(enabled, mode) {
    const what = enabled ? `Bật trợ lý AI chat (${mode === 'AWAY' ? 'chỉ ngoài giờ' : 'luôn trả lời'}) cho tất cả ${shopAi.totalShops} shop?` : 'Tắt trợ lý AI chat ở tất cả shop?'
    Alert.alert('Xác nhận', what, [
      { text: 'Hủy', style: 'cancel' },
      { text: 'Đồng ý', onPress: async () => {
        setBusy(true)
        try {
          const r = await post('/admin/system/ai/shop-chat', { enabled, mode })
          await reload()
          Alert.alert('Xong', enabled ? `Đã bật cho ${r.enabledShops} shop` : 'Đã tắt cho tất cả shop')
        } catch (e) {
          Alert.alert('Không áp dụng được', errorText(e))
        } finally {
          setBusy(false)
        }
      } }
    ])
  }

  const s = usage?.summary
  return (
    <ScrollView style={styles.page} contentContainerStyle={{ paddingVertical: 12 }} refreshControl={<RefreshControl refreshing={refreshing} onRefresh={refresh} />}>
      <Section title="Trợ lý AI" icon="🤖">
        <Row style={{ justifyContent: 'space-between', marginBottom: 12 }}>
          <View style={{ flex: 1 }}>
            <Text style={{ fontWeight: '600' }}>Bật tính năng AI</Text>
            <Text style={styles.muted}>Chatbot, viết mô tả, trả lời đánh giá...</Text>
          </View>
          <Switch value={!!c.enabled} disabled={busy} onValueChange={(v) => save({ enabled: v })}
                  trackColor={{ true: C.primary }} thumbColor="white" activeThumbColor="white" />
        </Row>
        <Select label="Nhà cung cấp" value={c.provider} options={PROVIDERS} onChange={(v) => v !== c.provider && save({ provider: v })} />
        <Row style={{ gap: 8, flexWrap: 'wrap' }}>
          <Chip text={ready ? '● Sẵn sàng' : `● ${c.status}`} tone={ready ? 'green' : 'amber'} />
          <Chip text={model} tone="grey" />
          <Chip text={keySource && keySource !== 'NONE' ? `Khóa: ${keySource === 'ENV' ? 'biến môi trường' : 'đã lưu'}` : 'Chưa có khóa API'} tone={keySource && keySource !== 'NONE' ? 'blue' : 'danger'} />
        </Row>
        <Button title={busy ? 'Đang kiểm tra...' : 'Kiểm tra kết nối'} kind="ghost" disabled={busy} onPress={runTest} style={{ marginTop: 12 }} />
        {test ? (
          <View style={{ marginTop: 10, padding: 10, borderRadius: 10, backgroundColor: test.ok ? C.greenSoft : C.dangerSoft }}>
            <Text style={{ color: test.ok ? C.green : C.danger, fontWeight: '600' }}>{test.ok ? '✓ Kết nối thành công' : '✕ Không kết nối được'}</Text>
            <Text style={{ marginTop: 2 }}>{test.message}</Text>
            {test.ok ? <Text style={styles.muted}>{test.model} · {test.latencyMs} ms{test.tokens ? ` · ${test.tokens} token` : ''}</Text> : null}
          </View>
        ) : null}
        <Text style={[styles.muted, { marginTop: 10, fontSize: 12 }]}>🔑 Khóa API và hạn mức chi phí nhập trên trang quản trị web (Hệ thống › AI & chi phí LLM).</Text>
      </Section>

      {shopAi ? (
        <Section title="Trợ lý AI chat cho các shop" icon="💬">
          <Text>Đang bật ở <Text style={{ fontWeight: '700' }}>{shopAi.enabledShops}</Text> / {shopAi.totalShops} shop{shopAi.awayShops ? ` (${shopAi.awayShops} shop chỉ trả lời ngoài giờ)` : ''}</Text>
          <Text style={[styles.muted, { marginTop: 4, fontSize: 12 }]}>Trợ lý trả lời khách theo sản phẩm, tồn kho, chính sách và đơn hàng; khách bấm "Gặp người bán" là chuyển cho shop. Shop vẫn tự tắt được.</Text>
          <Button title="Bật cho tất cả shop · luôn trả lời" disabled={busy} onPress={() => applyShopAi(true, 'ALWAYS')} style={{ marginTop: 10 }} />
          <Button title="Bật cho tất cả shop · chỉ ngoài giờ" kind="ghost" disabled={busy} onPress={() => applyShopAi(true, 'AWAY')} style={{ marginTop: 8 }} />
          <Button title="Tắt cho tất cả shop" kind="ghost" disabled={busy || !shopAi.enabledShops} onPress={() => applyShopAi(false)} style={{ marginTop: 8 }} />
        </Section>
      ) : null}

      {s ? (
        <Section title="Sử dụng tháng này" icon="📊">
          <Row style={{ gap: 8 }}>
            <Stat label="Lượt gọi" value={s.calls.toLocaleString('vi-VN')} hint={`${s.failed || 0} lỗi · ${s.blocked || 0} bị chặn`} />
            <Stat label="Chi phí" value={formatVnd(s.costVnd)} hint={c.budgetUsd ? `Hạn mức ${c.budgetUsd} USD` : 'Không giới hạn'} tone="amber" />
          </Row>
          <Row style={{ gap: 8, marginTop: 8 }}>
            <Stat label="Thành công" value={s.calls ? `${s.successRate ?? 0}%` : '—'} tone="green" />
            <Stat label="Thời gian TB" value={s.calls ? `${s.avgLatencyMs ?? 0} ms` : '—'} tone="blue" />
          </Row>
        </Section>
      ) : null}

      {nlu ? <NluCard nlu={nlu} onMode={setMode} /> : null}
    </ScrollView>
  )
}

// Shoppi's own NLU models (review-ai-service): how they score against the hand-written rules
function NluCard({ nlu, onMode }) {
  const q = nlu.queries || {}
  const sp = nlu.specs || {}
  const hw = q.report?.handwritten
  const slotPolicy = q.policy && hw?.slots?.[q.policy]
  const specSet = sp.report?.handwritten || (sp.report && Object.values(sp.report).find(r => r?.scores))
  const rows = [
    hw && ['Hiểu câu hỏi (thông số, giá)', hw.slots?.rules?.f1, slotPolicy?.f1],
    hw?.category && ['Đoán ngành hàng', hw.category.keyword, hw.category.combined],
    specSet && ['Trích thông số từ mô tả', specSet.scores?.rules?.f1, specSet.scores?.[sp.policy]?.f1]
  ].filter(Boolean)
  const state = nlu.mode === 'off' ? ['Đang tắt: chỉ dùng luật', 'grey'] : !nlu.configured ? ['Chưa nối dịch vụ AI', 'amber']
    : nlu.down ? ['Dịch vụ tạm không phản hồi', 'danger'] : q.trained ? ['Đang dùng', 'green'] : ['Chưa huấn luyện', 'amber']
  return (
    <Section title="Mô hình ngôn ngữ của Shoppi" icon="🧠">
      <Text style={[styles.muted, { marginBottom: 10 }]}>Mô hình tự huấn luyện trên dữ liệu sàn, giúp chatbot hiểu câu hỏi và tự điền thông số sản phẩm. Chỉ dùng khi tốt hơn bộ luật.</Text>
      <Chip text={state[0]} tone={state[1]} style={{ marginBottom: 10 }} />
      {rows.length ? (
        <View style={{ borderWidth: 1, borderColor: C.border, borderRadius: 10, overflow: 'hidden', marginBottom: 12 }}>
          <Row style={{ backgroundColor: C.bg, paddingVertical: 7, paddingHorizontal: 10 }}>
            <Text style={[styles.muted, { flex: 1, fontSize: 12 }]}>Bộ câu viết tay</Text>
            <Text style={[styles.muted, { width: 52, textAlign: 'right', fontSize: 12 }]}>Luật</Text>
            <Text style={[styles.muted, { width: 60, textAlign: 'right', fontSize: 12 }]}>Mô hình</Text>
          </Row>
          {rows.map(([label, rule, mine]) => (
            <Row key={label} style={{ paddingVertical: 8, paddingHorizontal: 10, borderTopWidth: 1, borderTopColor: C.border }}>
              <Text style={{ flex: 1, fontSize: 13 }}>{label}</Text>
              <Text style={{ width: 52, textAlign: 'right', color: C.muted }}>{pct(rule)}</Text>
              <Text style={{ width: 60, textAlign: 'right', fontWeight: '700', color: mine != null && rule != null && mine > rule ? C.green : C.text }}>{pct(mine)}</Text>
            </Row>
          ))}
        </View>
      ) : null}
      <Select label="Chế độ" value={nlu.mode || 'auto'} onChange={onMode}
              options={[{ value: 'auto', label: 'Tự động', hint: 'Dùng mô hình khi dịch vụ AI chạy, lỗi thì quay về luật' }, { value: 'off', label: 'Tắt', hint: 'Chỉ dùng bộ luật' }]} />
    </Section>
  )
}

// ==================== broadcast ====================

const TYPES = [
  { value: 'PROMOTION', label: '🎉 Khuyến mãi' }, { value: 'SYSTEM', label: '⚙️ Hệ thống' }, { value: 'ORDER', label: '📦 Đơn hàng' },
  { value: 'MESSAGE', label: '💬 Tin nhắn' }, { value: 'SUPPORT', label: '🛟 Hỗ trợ' }
]
const AUDIENCES = [{ value: 'ALL', label: 'Tất cả người dùng' }, { value: 'BUYER', label: 'Người mua' }, { value: 'SELLER', label: 'Người bán' }]
const AUDIENCE_TEXT = { BUYER: 'Người mua', SELLER: 'Người bán' }

export function AdminBroadcastScreen() {
  const { data: list, reload, refreshing, refresh } = useLoad(() => get('/admin/broadcasts'))
  const [f, setF] = useState({ type: 'PROMOTION', audience: 'ALL', title: '', content: '', link: '', sendEmail: false })
  const [busy, setBusy] = useState(false)
  const set = (k) => (v) => setF(x => ({ ...x, [k]: v }))
  const linkBad = f.link && !f.link.startsWith('/')

  function send() {
    const who = AUDIENCES.find(a => a.value === f.audience).label.toLowerCase()
    Alert.alert('Gửi thông báo?', `Gửi tới ${who}${f.sendEmail ? ', kèm email vào hộp thư' : ''}.`, [
      { text: 'Hủy', style: 'cancel' },
      {
        text: 'Gửi', onPress: async () => {
          setBusy(true)
          try {
            const r = await post('/admin/broadcasts', { ...f, audience: f.audience === 'ALL' ? null : f.audience, link: f.link.trim() || null })
            Alert.alert('Đã gửi', `${r.recipients ?? 0} người nhận${f.sendEmail ? ` · ${r.emails ?? 0} email` : ''}`)
            setF(x => ({ ...x, title: '', content: '', link: '' }))
            reload()
          } catch (e) {
            Alert.alert('Không gửi được', errorText(e))
          } finally {
            setBusy(false)
          }
        }
      }
    ])
  }

  return (
    <ScrollView style={styles.page} contentContainerStyle={{ paddingVertical: 12 }} keyboardShouldPersistTaps="handled"
                refreshControl={<RefreshControl refreshing={refreshing} onRefresh={refresh} />}>
      <Section title="Soạn thông báo" icon="📢">
        <Row style={{ gap: 8 }}>
          <View style={{ flex: 1 }}><Select label="Loại" value={f.type} options={TYPES} onChange={set('type')} /></View>
          <View style={{ flex: 1 }}><Select label="Gửi tới" value={f.audience} options={AUDIENCES} onChange={set('audience')} /></View>
        </Row>
        <Field label={`Tiêu đề (${f.title.length}/200)`} value={f.title} onChangeText={set('title')} maxLength={200} placeholder="VD: Siêu sale 12.12 đã bắt đầu" />
        <Field label={`Nội dung (${f.content.length}/1000)`} value={f.content} onChangeText={set('content')} maxLength={1000} multiline placeholder="Nội dung thông báo" />
        <Field label="Đường dẫn khi bấm (tùy chọn)" value={f.link} onChangeText={set('link')} autoCapitalize="none" placeholder="/flash-sale" />
        {linkBad ? <Text style={{ color: C.danger, marginTop: -8, marginBottom: 10, fontSize: 12 }}>Đường dẫn phải bắt đầu bằng /</Text> : null}
        <Row style={{ justifyContent: 'space-between', marginBottom: 12 }}>
          <View style={{ flex: 1 }}>
            <Text style={{ fontWeight: '600' }}>Gửi kèm email</Text>
            <Text style={styles.muted}>Vào Hộp thư Shoppi của từng người</Text>
          </View>
          <Switch value={f.sendEmail} onValueChange={set('sendEmail')} trackColor={{ true: C.primary }} thumbColor="white" activeThumbColor="white" />
        </Row>
        <Button title={busy ? 'Đang gửi...' : 'Gửi thông báo'} disabled={busy || !f.title.trim() || !f.content.trim() || linkBad} onPress={send} />
      </Section>

      <Section title="Đã gửi" icon="🗂">
        {!list ? <Text style={styles.muted}>Đang tải...</Text> : !list.length ? <Text style={styles.muted}>Chưa gửi thông báo nào.</Text> : list.map((b, i) => (
          <View key={b.id} style={{ paddingVertical: 10, borderTopWidth: i ? 1 : 0, borderTopColor: C.border }}>
            <Row style={{ gap: 6, marginBottom: 4 }}>
              <Chip text={TYPES.find(t => t.value === b.type)?.label || b.type} tone="primary" />
              <Chip text={AUDIENCE_TEXT[b.audience] || 'Tất cả'} tone="grey" />
            </Row>
            <Text style={{ fontWeight: '600' }}>{b.title}</Text>
            <Text numberOfLines={2} style={{ color: C.muted, marginTop: 2 }}>{b.content}</Text>
            <Text style={{ fontSize: 11.5, color: C.faint, marginTop: 4 }}>
              {formatDateTime(b.createdAt)} · {b.recipients} người nhận{b.emails ? ` · ${b.emails} email` : ''}
            </Text>
          </View>
        ))}
      </Section>
    </ScrollView>
  )
}

// ==================== payment gateways, carriers and e-mail (web: AdminGatewaysView + AdminEmailView) ====================

const SOURCE = { ADMIN: 'trang quản trị', ENV: 'biến môi trường', NONE: 'chưa cấu hình' }

export function AdminGatewaysScreen() {
  const { data, error, reload, refreshing, refresh } = useLoad(async () => {
    const [vnpay, momo, zalopay, ghn, ghtk, email] = await Promise.all([
      get('/admin/system/payment/vnpay').catch(() => null),
      get('/admin/system/payment/wallet/momo').catch(() => null),
      get('/admin/system/payment/wallet/zalopay').catch(() => null),
      get('/admin/system/shipping/ghn').catch(() => null),
      get('/admin/system/shipping/ghtk').catch(() => null),
      get('/admin/system/email/config').catch(() => null)
    ])
    return { vnpay, momo, zalopay, ghn, ghtk, email }
  })
  const [results, setResults] = useState({})
  const [busy, setBusy] = useState('')
  const [to, setTo] = useState('')
  if (!data) return error ? <Empty error={error} onRetry={reload} /> : <Loading />

  async function test(id, path, body) {
    setBusy(id)
    try {
      const r = await post(path, body)
      setResults(x => ({ ...x, [id]: { ok: r.ok !== false, message: r.message || 'Kết nối thành công' } }))
    } catch (e) {
      setResults(x => ({ ...x, [id]: { ok: false, message: errorText(e) } }))
    } finally {
      setBusy('')
    }
  }

  // one gateway: status chip, where its keys come from, its test button and the last answer
  const Gateway = ({ id, title, icon, c, offText, testPath }) => (
    <Section title={title} icon={icon}>
      {!c ? <Text style={styles.muted}>Không tải được cấu hình.</Text> : (
        <>
          <Row style={{ gap: 8, flexWrap: 'wrap' }}>
            <Chip text={c.ready ? (c.sandbox ? '● Đang hoạt động (sandbox)' : '● Đang hoạt động') : c.enabled ? `● Chưa đủ thông tin${offText ? ': ' + offText : ''}` : `● Đang tắt${offText ? ': ' + offText : ''}`}
                  tone={c.ready ? 'green' : 'amber'} />
            <Chip text={`Nguồn: ${SOURCE[c.source] || c.source}`} tone="grey" />
          </Row>
          {testPath && c.ready ? (
            <Button title={busy === id ? 'Đang kiểm tra...' : 'Kiểm tra kết nối'} kind="ghost" disabled={!!busy} onPress={() => test(id, testPath)} style={{ marginTop: 10 }} />
          ) : null}
          {results[id] ? <Text style={{ marginTop: 8, color: results[id].ok ? C.green : C.danger }}>{results[id].ok ? '✓ ' : '✕ '}{results[id].message}</Text> : null}
        </>
      )}
    </Section>
  )

  const e = data.email
  const st = e?.stats || {}
  return (
    <ScrollView style={styles.page} contentContainerStyle={{ paddingVertical: 12 }} keyboardShouldPersistTaps="handled"
                refreshControl={<RefreshControl refreshing={refreshing} onRefresh={refresh} />}>
      <Gateway id="vnpay" title="Cổng VNPay" icon="🏧" c={data.vnpay} offText="" />
      <Gateway id="momo" title="Ví MoMo" icon="🟣" c={data.momo} offText="dùng ví mô phỏng" testPath="/admin/system/payment/wallet/momo/test" />
      <Gateway id="zalopay" title="ZaloPay" icon="🔵" c={data.zalopay} offText="dùng ví mô phỏng" testPath="/admin/system/payment/wallet/zalopay/test" />
      <Gateway id="ghn" title="Giao Hàng Nhanh (GHN)" icon="🚚" c={data.ghn} offText="vận chuyển mô phỏng" testPath="/admin/system/shipping/ghn/test" />
      <Gateway id="ghtk" title="Giao Hàng Tiết Kiệm (GHTK)" icon="📦" c={data.ghtk} offText="vận chuyển mô phỏng" testPath="/admin/system/shipping/ghtk/test" />

      <Section title="Máy chủ email (SMTP)" icon="✉️">
        {!e ? <Text style={styles.muted}>Không tải được cấu hình.</Text> : (
          <>
            <Row style={{ gap: 8, flexWrap: 'wrap' }}>
              <Chip text={e.configured ? `● ${e.host}:${e.port}` : '● Chưa cấu hình: email chỉ được lưu lại'} tone={e.configured ? 'green' : 'amber'} />
              {e.configured ? <Chip text={e.from} tone="grey" /> : null}
            </Row>
            <Text style={[styles.muted, { marginTop: 8 }]}>7 ngày qua: {st.SENT || 0} đã gửi · {st.QUEUED || 0} đang chờ · {st.FAILED || 0} lỗi · {st.LOGGED || 0} chỉ lưu</Text>
            <Field label="Gửi email thử đến" value={to} onChangeText={setTo} keyboardType="email-address" autoCapitalize="none" placeholder="ban@gmail.com" />
            <Button title={busy === 'email' ? 'Đang gửi...' : 'Gửi email thử'} kind="ghost" disabled={!!busy || !to.trim()}
                    onPress={() => test('email', '/admin/system/email/test', { to: to.trim() })} />
            {results.email ? <Text style={{ marginTop: 8, color: results.email.ok ? C.green : C.danger }}>{results.email.ok ? '✓ ' : '✕ '}{results.email.message}</Text> : null}
          </>
        )}
      </Section>
      <Text style={[styles.muted, { marginHorizontal: 16, fontSize: 12 }]}>🔑 Khóa của các cổng và mật khẩu SMTP nhập trên trang quản trị web (Hệ thống › Thanh toán & vận chuyển, Hệ thống › Email).</Text>
    </ScrollView>
  )
}
