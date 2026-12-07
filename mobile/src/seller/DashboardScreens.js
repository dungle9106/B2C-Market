import React, { useState } from 'react'
import { Alert, KeyboardAvoidingView, Pressable, RefreshControl, ScrollView, Text, TextInput, View } from 'react-native'
import { get, post, errorText } from '../api'
import { useAuth } from '../auth'
import { PROVINCES } from '../provinces'
import { compact, compactVnd, formatDateTime, formatVnd } from '../format'
import { BottomBar, Button, C, Empty, Field, HeroHeader, IconTile, Loading, MenuGroup, MenuItem, Row, Section, Select, Stat, styles, useLoad } from '../ui'

function change(now, before) {
  if (!before) return 'Hôm qua: 0'
  const pct = Math.round(((now - before) / before) * 100)
  return `${pct >= 0 ? '▲' : '▼'} ${Math.abs(pct)}% so với hôm qua`
}

// "Dự báo doanh thu (AI)", as on the web: the next 30 days as bars, with the totals and the backtest
function RevenueForecast() {
  const { data: f } = useLoad(() => get('/seller/analytics/revenue-forecast'))
  if (!f) return null
  if (!f.enough) return <View style={styles.card}><Text style={styles.h2}>📈 Dự báo doanh thu</Text><Text style={styles.muted}>{f.message}</Text></View>
  const max = Math.max(1, ...f.forecast.map(d => d.high))
  return (
    <View style={styles.card}>
      <Text style={styles.h2}>📈 Dự báo doanh thu (AI)</Text>
      <Row style={{ justifyContent: 'space-between' }}>
        <View><Text style={styles.muted}>7 ngày tới</Text><Text style={{ color: C.primary, fontWeight: '600' }}>{formatVnd(f.next7)}</Text></View>
        <View><Text style={styles.muted}>30 ngày tới</Text><Text style={{ color: C.primary, fontWeight: '600' }}>{formatVnd(f.next30)}</Text></View>
        <View><Text style={styles.muted}>Cả tháng này</Text><Text style={{ color: C.primary, fontWeight: '600' }}>{formatVnd(f.monthProjected)}</Text></View>
      </Row>
      <Row style={{ alignItems: 'flex-end', height: 70, gap: 2, marginTop: 10 }}>
        {f.forecast.map(d => (
          <View key={d.date} style={{ flex: 1, height: Math.max(2, (d.value / max) * 70), backgroundColor: C.primary, opacity: 0.75, borderRadius: 1 }} />
        ))}
      </Row>
      <Text style={[styles.muted, { marginTop: 6, fontSize: 12 }]}>
        {f.changePercent != null ? `${f.changePercent >= 0 ? '▲' : '▼'} ${Math.abs(f.changePercent)}% so với 30 ngày qua · ` : ''}{f.method}
        {f.backtest ? ` · Kiểm tra lại ${f.backtest.days} ngày qua: sai ${f.usedBaseline ? f.backtest.baselineWape : f.backtest.wape}%/ngày` : ''}
      </Text>
    </View>
  )
}

export default function DashboardScreen({ navigation }) {
  const { data: s, error, refreshing, refresh, reload } = useLoad(() => get('/seller/dashboard/stats'))
  const { data: shop } = useLoad(() => get('/seller/shop'))
  if (!s) return error ? <Empty error={error} onRetry={reload} /> : <Loading />
  const go = (tab) => navigation.navigate('SellerTabs', { screen: tab })
  const orders = () => go('SellerOrders')
  return (
    <ScrollView style={styles.page} contentContainerStyle={{ paddingBottom: 20 }} refreshControl={<RefreshControl refreshing={refreshing} onRefresh={refresh} />}>
      <HeroHeader title={shop?.name || 'Shop của tôi'} subtitle="Kênh Người Bán Shoppi" avatar={(shop?.name || 'S').charAt(0).toUpperCase()}>
        <Row style={{ marginTop: 16, backgroundColor: 'rgba(255,255,255,0.16)', borderRadius: 14, paddingVertical: 10 }}>
          {[['Doanh thu', compactVnd(s.totalRevenue)], ['Đơn hàng', String(s.totalOrders)], ['Sản phẩm', String(s.totalProducts)]].map(([label, value], i) => (
            <View key={label} style={{ flex: 1, alignItems: 'center', borderLeftWidth: i ? 1 : 0, borderLeftColor: 'rgba(255,255,255,0.25)' }}>
              <Text style={{ color: 'white', fontWeight: '700', fontSize: 15 }} numberOfLines={1}>{value}</Text>
              <Text style={{ color: 'white', opacity: 0.85, fontSize: 11.5, marginTop: 2 }}>{label}</Text>
            </View>
          ))}
        </Row>
      </HeroHeader>
      {shop && shop.status !== 'APPROVED' ? (
        <View style={[styles.card, { backgroundColor: C.amberSoft }]}>
          <Text style={{ color: '#8a5a00' }}>
            {shop.status === 'PENDING' ? '⏳ Shop đang chờ Shoppi duyệt. Bạn vẫn có thể đăng sản phẩm.' : `⚠ Shop bị từ chối: ${shop.statusReason || ''}`}
          </Text>
        </View>
      ) : null}
      <Section title="Việc cần làm" icon="📋" action="Đơn hàng" onAction={orders}>
        <Row style={{ alignItems: 'flex-start' }}>
          <IconTile icon="📝" label="Chờ xác nhận" count={s.pendingOrders} onPress={orders} />
          <IconTile icon="📦" label="Chờ lấy hàng" count={s.toShipOrders} onPress={orders} tint={C.blueSoft} />
          <IconTile icon="🚚" label="Đang giao" count={s.shippingOrders} onPress={orders} tint={C.greenSoft} />
        </Row>
        <Row style={{ alignItems: 'flex-start', marginTop: 14 }}>
          <IconTile icon="↩" label="Trả hàng" count={s.pendingReturns} onPress={() => navigation.navigate('SellerReturns')} tint={C.amberSoft} />
          <IconTile icon="🚫" label="Hết hàng" count={s.outOfStockProducts} onPress={() => go('SellerProducts')} tint={C.dangerSoft} />
          <IconTile icon="❓" label="Câu hỏi chờ" count={s.unansweredQuestions} onPress={() => navigation.navigate('SellerQuestions')} tint="#f3ecff" />
        </Row>
      </Section>
      <Section title="Hôm nay" icon="☀️" action="Phân tích" onAction={() => navigation.navigate('Analytics')}>
        <Row style={{ gap: 8 }}>
          <Stat label="Doanh số" value={formatVnd(s.todaySales)} hint={change(s.todaySales, s.yesterdaySales)} />
          <Stat label="Đơn hàng" value={String(s.todayOrders)} hint={change(s.todayOrders, s.yesterdayOrders)} tone="blue" />
        </Row>
        <Row style={{ gap: 8, marginTop: 8 }}>
          <Stat label="Lượt truy cập" value={String(s.todayVisitors)} hint={change(s.todayVisitors, s.yesterdayVisitors)} tone="green" />
          <Stat label="Người mua" value={String(s.todayBuyers)} hint={change(s.todayBuyers, s.yesterdayBuyers)} tone="amber" />
        </Row>
      </Section>
      <RevenueForecast />
      {s.topProducts?.length ? (
        <Section title="Sản phẩm bán chạy" icon="🔥">
          {s.topProducts.slice(0, 5).map((p, i) => (
            <Row key={p.id} style={{ paddingVertical: 7, gap: 10, borderTopWidth: i ? 1 : 0, borderTopColor: C.border }}>
              <Text style={{ width: 22, height: 22, borderRadius: 11, textAlign: 'center', lineHeight: 22, fontSize: 12, fontWeight: '700', overflow: 'hidden',
                             backgroundColor: i < 3 ? C.primary : '#eef0f2', color: i < 3 ? 'white' : C.muted }}>{i + 1}</Text>
              <Text numberOfLines={1} style={{ flex: 1 }}>{p.name}</Text>
              <Text style={styles.muted}>Đã bán {compact(p.soldCount)}</Text>
            </Row>
          ))}
          <Text style={[styles.muted, { marginTop: 6, fontSize: 12 }]}>{s.hiddenProducts} sản phẩm đang ẩn</Text>
        </Section>
      ) : null}
      <MenuGroup title="Công cụ nhanh">
        <MenuItem icon="⭐" label="Trả lời đánh giá" hint="AI soạn sẵn" onPress={() => navigation.navigate('ReviewInbox')} />
        <MenuItem icon="📦" label="Dự báo nhập hàng" hint="AI" onPress={() => navigation.navigate('StockForecast')} />
        <MenuItem icon="🤖" label="Trợ lý bán hàng AI" hint="Hỏi về doanh số" onPress={() => navigation.navigate('SalesAssistant')} />
        <MenuItem icon="📊" label="Hiệu quả hoạt động" onPress={() => navigation.navigate('Performance')} />
      </MenuGroup>
    </ScrollView>
  )
}

// natural-language questions about the shop's sales, answered from the shop's own data
export function SalesAssistantScreen() {
  const { data: examples } = useLoad(() => get('/seller/ai/ask/examples'))
  const [q, setQ] = useState('')
  const [items, setItems] = useState([])
  const [busy, setBusy] = useState(false)

  async function ask(question = q) {
    if (!question.trim()) return
    setBusy(true)
    setQ('')
    try {
      const r = await post('/seller/ai/ask', { question })
      setItems(x => [{ question, answer: r.answer, suggestions: r.suggestions || [] }, ...x])
    } catch (e) {
      setItems(x => [{ question, answer: '⚠ ' + errorText(e), suggestions: [] }, ...x])
    } finally {
      setBusy(false)
    }
  }

  return (
    <KeyboardAvoidingView behavior="padding" style={styles.page} keyboardVerticalOffset={90}>
      <ScrollView contentContainerStyle={{ padding: 12 }}>
        {!items.length ? (
          <View style={[styles.card, { borderRadius: 8 }]}>
            <Text style={{ marginBottom: 6 }}>Hỏi về tình hình kinh doanh của shop, ví dụ:</Text>
            {(examples || []).slice(0, 6).map(e => <Text key={e} onPress={() => ask(e)} style={{ color: C.primary, marginTop: 6 }}>› {e}</Text>)}
          </View>
        ) : null}
        {items.map((it, i) => (
          <View key={i} style={{ marginBottom: 12 }}>
            <Text style={{ alignSelf: 'flex-end', backgroundColor: C.primary, color: 'white', padding: 10, borderRadius: 8, overflow: 'hidden', maxWidth: '80%' }}>{it.question}</Text>
            <View style={{ backgroundColor: 'white', padding: 10, borderRadius: 8, marginTop: 6 }}>
              <Text>{it.answer}</Text>
              {it.suggestions.slice(0, 3).map(s => <Text key={s} onPress={() => ask(s)} style={{ color: C.primary, marginTop: 6 }}>› {s}</Text>)}
            </View>
          </View>
        ))}
      </ScrollView>
      <BottomBar>
        <TextInput value={q} onChangeText={setQ} placeholder="VD: Doanh thu tuần này?" placeholderTextColor={C.faint} style={[styles.input, { flex: 1 }]} onSubmitEditing={() => ask()} />
        <Button title={busy ? '...' : 'Hỏi'} small onPress={() => ask()} disabled={busy || !q.trim()} />
      </BottomBar>
    </KeyboardAvoidingView>
  )
}

const LEVEL_COLOR = { GOOD: C.green, WARN: '#b26a00', DANGER: C.danger }

export function PerformanceScreen() {
  const { data: r, error, reload } = useLoad(() => get('/seller/performance'))
  if (!r) return error ? <Empty error={error} onRetry={reload} /> : <Loading />
  const m = r.metrics
  const pct = (v) => (v == null ? '—' : v + '%')
  return (
    <ScrollView style={styles.page}>
      <View style={[styles.card, { alignItems: 'center' }]}>
        <Text style={styles.muted}>Điểm Sao Quả Tạ (quý này)</Text>
        <Text style={{ fontSize: 40, fontWeight: '700', color: LEVEL_COLOR[r.level.key] || C.text }}>{r.points}</Text>
        <Text style={{ color: LEVEL_COLOR[r.level.key] || C.text }}>{r.level.text}</Text>
        <Text style={[styles.muted, { marginTop: 4 }]}>Đặt lại vào {formatDateTime(r.quarterEnds)}</Text>
      </View>
      <View style={styles.card}>
        <Text style={styles.h2}>Chỉ số 30 ngày</Text>
        {[['Đơn hàng', m.orders], ['Tỷ lệ đơn không thành công', pct(m.nfrPercent)], ['Tỷ lệ giao hàng trễ', pct(m.latePercent)],
          ['Tỷ lệ phản hồi chat', pct(m.chatResponsePercent)], ['Đánh giá shop', m.rating ? `${m.rating}★ (${m.ratingCount})` : '—']]
          .map(([k, v]) => <Row key={k} style={{ justifyContent: 'space-between', paddingVertical: 5 }}><Text style={styles.muted}>{k}</Text><Text>{v}</Text></Row>)}
      </View>
      <View style={styles.card}>
        <Text style={styles.h2}>{r.favorite ? '⭐ Shop Yêu thích' : 'Tiêu chí Shop Yêu thích'}</Text>
        {r.favoriteCriteria.map(c => (
          <Row key={c.key} style={{ justifyContent: 'space-between', paddingVertical: 5, gap: 10 }}>
            <Text style={{ flex: 1 }}>{c.ok ? '✅' : '⬜'} {c.label}</Text>
            <Text style={styles.muted}>{c.value}</Text>
          </Row>
        ))}
      </View>
      <View style={styles.card}>
        <Text style={styles.h2}>Lịch sử điểm phạt</Text>
        {r.penalties.map(p => (
          <View key={p.id} style={{ paddingVertical: 6, borderTopWidth: 1, borderTopColor: C.border, opacity: p.revoked ? 0.5 : 1 }}>
            <Text>+{p.points} điểm: {p.reason}{p.revoked ? ' (đã hủy)' : ''}</Text>
            <Text style={{ fontSize: 11, color: C.faint }}>{formatDateTime(p.createdAt)}</Text>
          </View>
        ))}
        {!r.penalties.length ? <Text style={styles.muted}>Không có điểm phạt nào 🎉</Text> : null}
      </View>
    </ScrollView>
  )
}

export function SellerAccountScreen({ navigation }) {
  const { user, signOut } = useAuth()
  const { data: shop } = useLoad(() => get('/seller/shop'))
  return (
    <ScrollView style={styles.page} contentContainerStyle={{ paddingBottom: 24 }}>
      <HeroHeader title={shop?.name || 'Shop của tôi'} subtitle={`${user?.fullName || ''} · ${user?.email || ''}`} avatar={(shop?.name || 'S').charAt(0).toUpperCase()} />
      {shop ? (
        <Section>
          <Text style={{ marginBottom: 4 }}>📍 Lấy hàng: {shop.pickupAddress}{shop.province ? `, ${shop.province}` : ''}</Text>
          <Text style={{ marginBottom: 4 }}>📞 {shop.pickupPhone}</Text>
          <Text>↩ Đổi trả {shop.defaultReturnDays} ngày · chuẩn bị hàng {shop.handlingDays} ngày</Text>
        </Section>
      ) : null}
      <MenuGroup title="Đơn hàng & Chăm sóc khách hàng">
        <MenuItem icon="↩" label="Trả hàng/Hoàn tiền" onPress={() => navigation.navigate('SellerReturns')} />
        <MenuItem icon="⭐" label="Trả lời đánh giá" onPress={() => navigation.navigate('ReviewInbox')} />
        <MenuItem icon="❓" label="Hỏi đáp sản phẩm" onPress={() => navigation.navigate('SellerQuestions')} />
        <MenuItem icon="💬" label="Tin nhắn tự động & mẫu trả lời" onPress={() => navigation.navigate('CareSettings')} />
        <MenuItem icon="🔔" label="Thông báo" onPress={() => navigation.navigate('SellerNotifications')} />
        <MenuItem icon="📬" label="Hộp thư Shoppi" hint="Email từ Shoppi" onPress={() => navigation.navigate('Mailbox')} />
      </MenuGroup>
      <MenuGroup title="Kênh Marketing">
        <MenuItem icon="🎟" label="Mã giảm giá của Shop" onPress={() => navigation.navigate('SellerVouchers')} />
        <MenuItem icon="⚡" label="Flash Sale của Shop" onPress={() => navigation.navigate('SellerFlashSale')} />
        <MenuItem icon="🏬" label="Đăng ký Shoppi Flash Sale" onPress={() => navigation.navigate('SellerFlashEvents')} />
        <MenuItem icon="🎁" label="Combo khuyến mãi" onPress={() => navigation.navigate('SellerCombos')} />
        <MenuItem icon="🔥" label="Mua kèm deal sốc / Quà tặng" onPress={() => navigation.navigate('SellerAddOnDeals')} />
        <MenuItem icon="📣" label="Quảng cáo Shoppi" onPress={() => navigation.navigate('SellerAds')} />
        <MenuItem icon="🎬" label="Shoppi Video" onPress={() => navigation.navigate('SellerVideos')} />
      </MenuGroup>
      <MenuGroup title="Báo cáo & AI">
        <MenuItem icon="📈" label="Phân tích bán hàng" hint="Doanh thu, lượt xem" onPress={() => navigation.navigate('Analytics')} />
        <MenuItem icon="💰" label="Doanh thu & Đối soát" onPress={() => navigation.navigate('Finance')} />
        <MenuItem icon="📊" label="Hiệu quả hoạt động" onPress={() => navigation.navigate('Performance')} />
        <MenuItem icon="🤖" label="Trợ lý bán hàng AI" onPress={() => navigation.navigate('SalesAssistant')} />
        <MenuItem icon="✨" label="AI phân tích đánh giá" onPress={() => navigation.navigate('AIReviews')} />
        <MenuItem icon="🗓" label="AI gợi ý thời điểm khuyến mãi" onPress={() => navigation.navigate('PromoTiming')} />
        <MenuItem icon="📦" label="Tồn kho" onPress={() => navigation.navigate('Inventory')} />
        <MenuItem icon="🔮" label="Dự báo nhập hàng (AI)" onPress={() => navigation.navigate('StockForecast')} />
      </MenuGroup>
      <MenuGroup title="Quản lý Shop">
        <MenuItem icon="🏪" label="Hồ sơ Shop" onPress={() => navigation.navigate('ShopSettings')} />
        <MenuItem icon="🗂" label="Danh mục của Shop" onPress={() => navigation.navigate('ShopCategories')} />
        <MenuItem icon="📜" label="Chính sách Shop" hint="Đổi trả, vận chuyển" onPress={() => navigation.navigate('ShopPolicies')} />
        <MenuItem icon="✅" label="Xác minh Shop" onPress={() => navigation.navigate('ShopVerification')} />
      </MenuGroup>
      <MenuGroup title="Tài khoản & Hỗ trợ">
        <MenuItem icon="🔒" label="Bảo mật tài khoản" hint="Mật khẩu, 2 lớp, thiết bị" onPress={() => navigation.navigate('Security')} />
        <MenuItem icon="🛟" label="Hỗ trợ từ Shoppi" onPress={() => navigation.navigate('HelpCenter')} />
        <MenuItem icon="📄" label="Chính sách Shoppi" onPress={() => navigation.navigate('Policies')} />
      </MenuGroup>
      <Button title="Đăng xuất" kind="ghost" style={{ marginHorizontal: 12, marginTop: 4 }}
              onPress={() => Alert.alert('Đăng xuất?', '', [{ text: 'Hủy' }, { text: 'Đăng xuất', style: 'destructive', onPress: signOut }])} />
    </ScrollView>
  )
}

export function RegisterShopScreen() {
  const { user, signIn, signOut } = useAuth()
  const [f, setF] = useState({ name: '', pickupAddress: '', pickupPhone: user?.phone || '', province: null })
  const [busy, setBusy] = useState(false)
  const set = (k) => (v) => setF(x => ({ ...x, [k]: v }))
  async function submit() {
    setBusy(true)
    try {
      const res = await post('/seller/apply', f)
      await signIn({ ...res, refreshToken: res.refreshToken ?? undefined })
    } catch (e) {
      Alert.alert('Không đăng ký được', errorText(e))
    } finally {
      setBusy(false)
    }
  }
  return (
    <ScrollView style={{ flex: 1, backgroundColor: 'white' }} contentContainerStyle={{ padding: 20, paddingTop: 64 }} keyboardShouldPersistTaps="handled">
      <Text style={{ fontSize: 22, fontWeight: '600', color: C.primary }}>Đăng ký bán hàng</Text>
      <Text style={[styles.muted, { marginBottom: 20 }]}>Xin chào {user?.fullName}, tài khoản của bạn chưa có shop. Điền thông tin để mở shop trên Shoppi.</Text>
      <Field label="Tên shop" value={f.name} onChangeText={set('name')} />
      <Field label="Địa chỉ lấy hàng" value={f.pickupAddress} onChangeText={set('pickupAddress')} />
      <Select label="Tỉnh/Thành phố" value={f.province} options={PROVINCES} onChange={set('province')} />
      <Field label="Số điện thoại" value={f.pickupPhone} onChangeText={set('pickupPhone')} keyboardType="phone-pad" />
      <Button title={busy ? 'Đang gửi...' : 'Mở shop'} onPress={submit} disabled={busy || !f.name || !f.province} />
      <Button title="Đăng nhập tài khoản khác" kind="ghost" onPress={signOut} style={{ marginTop: 12 }} />
    </ScrollView>
  )
}

