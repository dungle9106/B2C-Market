// Shared building blocks: Shoppi orange, rounded white cards with a soft shadow on a light grey page.
// Every screen uses these, so the look is changed here once (cards, buttons, inputs, tabs, product cards,
// headers, menu groups, tab bar and stack header options).
import React, { useCallback, useState } from 'react'
import { ActivityIndicator, FlatList, Image, Modal, Platform, Pressable, StyleSheet, Text, TextInput, View } from 'react-native'
import { useFocusEffect } from '@react-navigation/native'
import { useSafeAreaInsets } from 'react-native-safe-area-context'
import { fileUrl, errorText } from './api'
import { formatVnd, compact } from './format'

export const C = {
  primary: '#ee4d2d',
  primaryDark: '#d0381a',
  primarySoft: '#fff1ec',
  bg: '#f3f4f6',
  card: '#ffffff',
  text: '#1f2328',
  muted: '#6b7280',
  faint: '#b8bdc6',
  border: '#eceef1',
  green: '#16a389',
  greenSoft: '#e7f7f3',
  blue: '#2f7cf6',
  blueSoft: '#eaf2ff',
  amber: '#f59e0b',
  amberSoft: '#fff6e0',
  danger: '#e0243a',
  dangerSoft: '#fdecee'
}

// a soft shadow (elevation on Android)
export const shadow = Platform.select({
  ios: { shadowColor: '#1f2328', shadowOpacity: 0.07, shadowRadius: 10, shadowOffset: { width: 0, height: 3 } },
  default: { elevation: 2 }
})

// Loads data whenever the screen comes into focus; reload() for pull-to-refresh and after actions.
export function useLoad(fn, deps = []) {
  const [data, setData] = useState(null)
  const [error, setError] = useState(null)
  const [refreshing, setRefreshing] = useState(false)
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const run = useCallback(async (pull = false) => {
    if (pull) setRefreshing(true)
    try {
      setData(await fn())
      setError(null)
    } catch (e) {
      setError(errorText(e))
    } finally {
      setRefreshing(false)
    }
  }, deps)
  useFocusEffect(useCallback(() => { run() }, [run]))
  return { data, setData, error, refreshing, reload: run, refresh: () => run(true) }
}

export function Button({ title, onPress, kind = 'primary', small, disabled, style }) {
  const s = kind === 'primary' ? styles.btnPrimary : kind === 'danger' ? styles.btnDanger : styles.btnGhost
  const t = kind === 'primary' ? styles.btnTextPrimary : kind === 'danger' ? styles.btnTextDanger : styles.btnTextGhost
  return (
    <Pressable onPress={onPress} disabled={disabled}
               style={({ pressed }) => [styles.btn, small && styles.btnSmall, s, (disabled || pressed) && { opacity: disabled ? 0.45 : 0.75 }, style]}>
      <Text style={[styles.btnText, small && { fontSize: 13 }, t]}>{title}</Text>
    </Pressable>
  )
}

export function Field({ label, style, ...props }) {
  return (
    <View style={[{ marginBottom: 12 }, style]}>
      {label ? <Text style={styles.label}>{label}</Text> : null}
      <TextInput placeholderTextColor={C.faint} style={[styles.input, props.multiline && { minHeight: 80, textAlignVertical: 'top' }]} {...props} />
    </View>
  )
}

export const Card = ({ children, style }) => <View style={[styles.card, style]}>{children}</View>

export const Loading = () => <View style={styles.center}><ActivityIndicator color={C.primary} size="large" /></View>

export function Empty({ text, error, onRetry, icon }) {
  return (
    <View style={styles.center}>
      <View style={styles.emptyIcon}><Text style={{ fontSize: 30 }}>{error ? '⚠️' : icon || '📭'}</Text></View>
      <Text style={{ color: error ? C.danger : C.muted, textAlign: 'center', lineHeight: 20 }}>{error || text}</Text>
      {error && onRetry ? <Button title="Thử lại" kind="ghost" small onPress={onRetry} style={{ marginTop: 12 }} /> : null}
    </View>
  )
}

export function Img({ uri, style }) {
  const url = fileUrl(uri)
  return url ? <Image source={{ uri: url }} style={[{ backgroundColor: '#eee' }, style]} />
    : <View style={[{ backgroundColor: '#eee', alignItems: 'center', justifyContent: 'center' }, style]}><Text style={{ color: C.faint }}>🛍</Text></View>
}

export const Badge = ({ text, color = C.primary, bg }) => (
  <Text style={[styles.badge, { color, backgroundColor: bg || color + '1a' }]}>{text}</Text>
)

export function Tabs({ items, value, onChange }) {
  return (
    <View style={styles.tabs}>
      {items.map(t => (
        <Pressable key={t.key} onPress={() => onChange(t.key)} style={[styles.tab, value === t.key && styles.tabActive]}>
          <Text numberOfLines={1} style={[styles.tabText, value === t.key && { color: C.primary }]}>
            {t.label}{t.count ? ` (${t.count})` : ''}
          </Text>
        </Pressable>
      ))}
    </View>
  )
}

export function ProductCard({ p, onPress }) {
  return (
    <Pressable onPress={onPress} style={styles.product}>
      <Img uri={p.thumbnailUrl} style={{ width: '100%', aspectRatio: 1 }} />
      {p.discountPercent ? <Text style={styles.discount}>-{p.discountPercent}%</Text> : null}
      <View style={{ padding: 9, flex: 1 }}>
        <Text numberOfLines={2} style={{ fontSize: 13, color: C.text, minHeight: 34, lineHeight: 17 }}>
          {p.shopMall ? <Text style={styles.mall}> Mall </Text> : p.shopFavorite ? <Text style={styles.fav}> Yêu thích </Text> : null}{p.shopMall || p.shopFavorite ? ' ' : ''}{p.name}
        </Text>
        <View style={{ flexDirection: 'row', gap: 4, marginTop: 4, minHeight: 16 }}>
          {p.freeShipping ? <Badge text="Freeship" color={C.green} /> : null}
          {p.flashSale ? <Badge text="⚡ Flash Sale" /> : null}
        </View>
        <View style={{ flexDirection: 'row', alignItems: 'flex-end', justifyContent: 'space-between', marginTop: 6 }}>
          <Text style={{ color: C.primary, fontSize: 15, fontWeight: '700' }}>{formatVnd(p.price)}</Text>
          <Text style={{ color: C.muted, fontSize: 11 }}>Đã bán {compact(p.soldCount)}</Text>
        </View>
      </View>
    </Pressable>
  )
}

// bar pinned to the bottom of a screen, kept above Android's navigation bar (edge-to-edge)
export function BottomBar({ children, tight }) {
  const { bottom } = useSafeAreaInsets()
  return <View style={[styles.bottomBar, tight && { padding: 0, gap: 0 }, { paddingBottom: (tight ? 0 : 10) + bottom }]}>{children}</View>
}

// a tappable field that opens a list of options
export function Select({ label, value, options, onChange, placeholder = 'Chọn' }) {
  const [open, setOpen] = useState(false)
  const items = options.map(o => (typeof o === 'object' ? o : { value: o, label: o }))
  const current = items.find(o => o.value === value)
  return (
    <View style={{ marginBottom: 12 }}>
      {label ? <Text style={styles.label}>{label}</Text> : null}
      <Pressable onPress={() => setOpen(true)} style={[styles.input, { flexDirection: 'row', justifyContent: 'space-between' }]}>
        <Text style={{ color: current ? C.text : C.faint, fontSize: 15, flex: 1 }} numberOfLines={1}>{current ? current.label : placeholder}</Text>
        <Text style={{ color: C.faint }}>▾</Text>
      </Pressable>
      <Modal visible={open} transparent animationType="slide" onRequestClose={() => setOpen(false)}>
        <Pressable style={{ flex: 1, backgroundColor: 'rgba(0,0,0,.4)' }} onPress={() => setOpen(false)} />
        <View style={{ backgroundColor: 'white', maxHeight: '60%' }}>
          <Text style={[styles.h2, { padding: 14, marginBottom: 0, borderBottomWidth: 1, borderBottomColor: C.border }]}>{label || placeholder}</Text>
          <FlatList data={items} keyExtractor={o => String(o.value)}
                    renderItem={({ item }) => (
                      <Pressable onPress={() => { onChange(item.value); setOpen(false) }} style={{ padding: 14, borderBottomWidth: 1, borderBottomColor: C.border }}>
                        <Text style={{ color: item.value === value ? C.primary : C.text }}>{item.label}</Text>
                        {item.hint ? <Text style={styles.muted}>{item.hint}</Text> : null}
                      </Pressable>
                    )} />
        </View>
      </Modal>
    </View>
  )
}

// ---------- layout pieces used by the main screens ----------

// orange header at the top of a tab (safe area, rounded bottom); children below the title (stats, search...)
export function HeroHeader({ title, subtitle, avatar, right, children, style }) {
  const { top } = useSafeAreaInsets()
  return (
    <View style={[styles.hero, { paddingTop: top + 14 }, style]}>
      <View style={styles.heroBubble} />
      <View style={[styles.heroBubble, { right: undefined, left: -50, top: undefined, bottom: -70, width: 140, height: 140, opacity: 0.08 }]} />
      <Row style={{ gap: 12 }}>
        {avatar ? (
          <View style={styles.avatar}><Text style={{ fontSize: 22, color: C.primary, fontWeight: '700' }}>{avatar}</Text></View>
        ) : null}
        <View style={{ flex: 1 }}>
          <Text style={{ color: 'white', fontSize: 20, fontWeight: '700' }} numberOfLines={1}>{title}</Text>
          {subtitle ? <Text style={{ color: 'white', opacity: 0.88, marginTop: 2, fontSize: 13 }} numberOfLines={2}>{subtitle}</Text> : null}
        </View>
        {right}
      </Row>
      {children}
    </View>
  )
}

// a white card with a title row and an optional "Xem tất cả ›" action
export function Section({ title, icon, action, onAction, children, style, bodyStyle }) {
  return (
    <View style={[styles.card, style]}>
      {title ? (
        <Row style={{ justifyContent: 'space-between', marginBottom: 10 }}>
          <Text style={styles.sectionTitle}>{icon ? `${icon}  ` : ''}{title}</Text>
          {action ? <Text onPress={onAction} style={{ color: C.primary, fontSize: 13, fontWeight: '500' }}>{action} ›</Text> : null}
        </Row>
      ) : null}
      <View style={bodyStyle}>{children}</View>
    </View>
  )
}

// one figure in a tinted tile: { label, value, hint, tone: 'primary' | 'green' | 'blue' | 'amber' }
export function Stat({ label, value, hint, tone = 'primary', onPress, style }) {
  const tones = { primary: [C.primary, C.primarySoft], green: [C.green, C.greenSoft], blue: [C.blue, C.blueSoft], amber: ['#b7791f', C.amberSoft], danger: [C.danger, C.dangerSoft] }
  const [fg, bg] = tones[tone] || tones.primary
  return (
    <Pressable onPress={onPress} disabled={!onPress} style={[{ flex: 1, backgroundColor: bg, borderRadius: 12, padding: 12, minWidth: 0 }, style]}>
      <Text style={{ color: C.muted, fontSize: 12 }} numberOfLines={1}>{label}</Text>
      <Text style={{ color: fg, fontSize: 18, fontWeight: '700', marginTop: 4 }} numberOfLines={1} adjustsFontSizeToFit>{value}</Text>
      {hint ? <Text style={{ color: C.muted, fontSize: 11, marginTop: 2 }} numberOfLines={1}>{hint}</Text> : null}
    </Pressable>
  )
}

// a round icon with a label under it (home shortcuts, order states)
export function IconTile({ icon, label, onPress, count, tint = C.primarySoft, size = 46 }) {
  return (
    <Pressable onPress={onPress} style={({ pressed }) => [{ flex: 1, alignItems: 'center', opacity: pressed ? 0.6 : 1 }]}>
      <View style={{ width: size, height: size, borderRadius: size / 2.6, backgroundColor: tint, alignItems: 'center', justifyContent: 'center' }}>
        <Text style={{ fontSize: size * 0.46 }}>{icon}</Text>
        {count ? <Text style={styles.countBadge}>{count > 99 ? '99+' : count}</Text> : null}
      </View>
      <Text numberOfLines={2} style={{ fontSize: 11.5, marginTop: 6, color: C.text, textAlign: 'center' }}>{label}</Text>
    </Pressable>
  )
}

// a list of menu rows in one rounded card: <MenuGroup title="Tiện ích"><MenuItem .../></MenuGroup>
export function MenuGroup({ title, children, style }) {
  const rows = React.Children.toArray(children).filter(Boolean)
  return (
    <View style={[{ marginHorizontal: 12, marginBottom: 12 }, style]}>
      {title ? <Text style={styles.groupTitle}>{title}</Text> : null}
      <View style={[{ backgroundColor: C.card, borderRadius: 14, overflow: 'hidden' }, shadow]}>
        {rows.map((r, i) => React.cloneElement(r, { last: i === rows.length - 1, grouped: true }))}
      </View>
    </View>
  )
}

const MENU_TINTS = ['#fff1ec', '#eaf2ff', '#e7f7f3', '#fff6e0', '#f3ecff', '#fdecee']
export function MenuItem({ icon, label, hint, onPress, last, grouped, tint, danger }) {
  const bg = tint || MENU_TINTS[(label || '').length % MENU_TINTS.length]
  return (
    <Pressable onPress={onPress}
               style={({ pressed }) => [styles.menuItem, !grouped && [styles.menuAlone, shadow], pressed && { backgroundColor: '#f7f7f8' }]}>
      <View style={[styles.menuIcon, { backgroundColor: bg }]}><Text style={{ fontSize: 17 }}>{icon}</Text></View>
      <View style={[{ flex: 1, flexDirection: 'row', alignItems: 'center', alignSelf: 'stretch', paddingVertical: 14, paddingRight: 14 },
        !last && grouped && { borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: '#e3e5e8' }]}>
        <Text style={{ flex: 1, fontSize: 15, color: danger ? C.danger : C.text }} numberOfLines={1}>{label}</Text>
        {hint ? <Text style={[styles.muted, { maxWidth: '50%' }]} numberOfLines={1}>{hint} </Text> : null}
        <Text style={{ color: C.faint, fontSize: 20, marginLeft: 4 }}>›</Text>
      </View>
    </Pressable>
  )
}

// small rounded label with a tone: <Chip text="Đang giao" tone="blue" />
export function Chip({ text, tone = 'primary', style }) {
  const tones = { primary: [C.primary, C.primarySoft], green: [C.green, C.greenSoft], blue: [C.blue, C.blueSoft], amber: ['#b7791f', C.amberSoft], danger: [C.danger, C.dangerSoft], grey: [C.muted, '#eef0f2'] }
  const [fg, bg] = tones[tone] || tones.primary
  return <Text style={[{ color: fg, backgroundColor: bg, fontSize: 11.5, fontWeight: '600', paddingHorizontal: 8, paddingVertical: 3, borderRadius: 20, overflow: 'hidden', alignSelf: 'flex-start' }, style]}>{text}</Text>
}

// ---------- navigation look (bottom tabs, stack headers) ----------

// a tab icon: the glyph in a tinted pill when the tab is open
export const tabIcon = (glyph) => function TabIcon({ focused }) {
  return (
    <View style={{ width: 46, height: 28, borderRadius: 14, alignItems: 'center', justifyContent: 'center', backgroundColor: focused ? C.primarySoft : 'transparent' }}>
      <Text style={{ fontSize: 19, opacity: focused ? 1 : 0.55 }}>{glyph}</Text>
    </View>
  )
}

export const TAB_OPTIONS = {
  tabBarActiveTintColor: C.primary,
  tabBarInactiveTintColor: C.muted,
  tabBarLabelStyle: { fontSize: 11, fontWeight: '600', marginTop: 2 },
  tabBarStyle: { borderTopWidth: 0, backgroundColor: 'white', height: Platform.OS === 'ios' ? 86 : 64, paddingTop: 6, ...shadow, elevation: 12 },
  headerTitleStyle: { fontWeight: '700', fontSize: 17, color: C.text },
  headerShadowVisible: false,
  headerTintColor: C.text,
  sceneStyle: { backgroundColor: C.bg }
}

export const STACK_OPTIONS = {
  headerTintColor: C.primary,
  headerTitleStyle: { color: C.text, fontWeight: '700', fontSize: 17 },
  headerShadowVisible: false,
  contentStyle: { backgroundColor: C.bg }
}

export const Row = ({ children, style }) => <View style={[{ flexDirection: 'row', alignItems: 'center' }, style]}>{children}</View>

export function Stars({ value, size = 12 }) {
  const full = Math.round(value || 0)
  return <Text style={{ color: '#ffce3d', fontSize: size }}>{'★'.repeat(full)}<Text style={{ color: C.faint }}>{'★'.repeat(5 - full)}</Text></Text>
}

export const styles = StyleSheet.create({
  page: { flex: 1, backgroundColor: C.bg },
  center: { flex: 1, alignItems: 'center', justifyContent: 'center', padding: 28, minHeight: 220 },
  emptyIcon: { width: 68, height: 68, borderRadius: 34, backgroundColor: 'white', alignItems: 'center', justifyContent: 'center', marginBottom: 12, ...shadow },
  card: { backgroundColor: C.card, padding: 14, marginHorizontal: 12, marginBottom: 10, borderRadius: 14, ...shadow },
  h2: { fontSize: 16, fontWeight: '700', color: C.text, marginBottom: 8 },
  sectionTitle: { fontSize: 16, fontWeight: '700', color: C.text },
  groupTitle: { fontSize: 12.5, fontWeight: '700', color: C.muted, marginBottom: 6, marginLeft: 4, textTransform: 'uppercase', letterSpacing: 0.4 },
  muted: { color: C.muted, fontSize: 13 },
  label: { color: C.muted, fontSize: 13, marginBottom: 5, fontWeight: '500' },
  input: { borderWidth: 1, borderColor: '#e2e5e9', borderRadius: 10, paddingHorizontal: 13, paddingVertical: 11, fontSize: 15, color: C.text, backgroundColor: '#fbfbfc' },
  btn: { paddingVertical: 12, paddingHorizontal: 18, borderRadius: 10, alignItems: 'center', justifyContent: 'center', borderWidth: 1 },
  btnSmall: { paddingVertical: 7, paddingHorizontal: 13, borderRadius: 8 },
  btnPrimary: { backgroundColor: C.primary, borderColor: C.primary },
  btnGhost: { backgroundColor: 'white', borderColor: '#dfe2e6' },
  btnDanger: { backgroundColor: 'white', borderColor: C.danger },
  btnText: { fontSize: 15, fontWeight: '600' },
  btnTextPrimary: { color: 'white' },
  btnTextGhost: { color: C.text },
  btnTextDanger: { color: C.danger },
  badge: { fontSize: 10, fontWeight: '600', paddingHorizontal: 5, paddingVertical: 2, borderRadius: 4, overflow: 'hidden' },
  tabs: { flexDirection: 'row', backgroundColor: 'white', borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: '#e3e5e8', marginBottom: 10 },
  tab: { flex: 1, paddingVertical: 13, alignItems: 'center', borderBottomWidth: 3, borderBottomColor: 'transparent' },
  tabActive: { borderBottomColor: C.primary },
  tabText: { fontSize: 13, color: C.muted, fontWeight: '600' },
  product: { flex: 1, backgroundColor: 'white', margin: 5, borderRadius: 12, overflow: 'hidden', ...shadow },
  discount: { position: 'absolute', top: 0, right: 0, backgroundColor: '#ffe14d', color: C.primaryDark, fontSize: 11, fontWeight: '700', paddingHorizontal: 6, paddingVertical: 3, borderBottomLeftRadius: 10, overflow: 'hidden' },
  fav: { backgroundColor: C.primary, color: 'white', fontSize: 10, fontWeight: '600' },
  mall: { backgroundColor: '#d0011b', color: 'white', fontSize: 10, fontWeight: '600' },
  divider: { height: StyleSheet.hairlineWidth, backgroundColor: '#dfe2e6', marginVertical: 12 },
  bottomBar: { flexDirection: 'row', alignItems: 'center', backgroundColor: 'white', padding: 10, paddingHorizontal: 12, gap: 10, ...shadow, elevation: 12 },
  hero: { backgroundColor: C.primary, paddingHorizontal: 16, paddingBottom: 18, borderBottomLeftRadius: 22, borderBottomRightRadius: 22, marginBottom: 12, overflow: 'hidden' },
  heroBubble: { position: 'absolute', right: -40, top: -40, width: 170, height: 170, borderRadius: 100, backgroundColor: 'white', opacity: 0.1 },
  avatar: { width: 54, height: 54, borderRadius: 27, backgroundColor: 'white', alignItems: 'center', justifyContent: 'center', borderWidth: 3, borderColor: 'rgba(255,255,255,0.5)' },
  countBadge: { position: 'absolute', right: -6, top: -5, minWidth: 18, textAlign: 'center', backgroundColor: C.primary, color: 'white', fontSize: 10, fontWeight: '700', borderRadius: 9, paddingHorizontal: 4, paddingVertical: 1, overflow: 'hidden', borderWidth: 1.5, borderColor: 'white' },
  menuItem: { flexDirection: 'row', alignItems: 'center', backgroundColor: 'white', paddingLeft: 14, gap: 12 },
  menuAlone: { marginHorizontal: 12, marginBottom: 8, borderRadius: 14 },
  menuIcon: { width: 34, height: 34, borderRadius: 10, alignItems: 'center', justifyContent: 'center' }
})
