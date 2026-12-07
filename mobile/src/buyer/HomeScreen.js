import React, { useCallback, useEffect, useState } from 'react'
import { FlatList, Pressable, RefreshControl, ScrollView, Text, View } from 'react-native'
import { useSafeAreaInsets } from 'react-native-safe-area-context'
import { get, errorText } from '../api'
import { formatVnd } from '../format'
import { C, Empty, IconTile, Img, ProductCard, Row, shadow, styles } from '../ui'
import { HomePromos } from './MoreScreens'

// category glyph by its name (first matching word wins); unknown names get a generic tag
const CATEGORY_ICONS = [
  ['trẻ em', '🧒'], ['thời trang', '👕'], ['máy ảnh', '📷'], ['đồng hồ', '⌚'], ['điện gia dụng', '🔌'], ['điện tử', '📱'],
  ['gia dụng', '🍳'], ['mỹ phẩm', '💄'], ['sức khỏe', '💊'], ['mẹ & bé', '🍼'], ['balo', '👜'], ['trang sức', '💍'],
  ['thể thao', '⚽'], ['ô tô', '🛵'], ['bách hóa', '🛒'], ['sách', '📚'], ['đồ chơi', '🧸'], ['thú cưng', '🐶'],
  ['giặt', '🧺'], ['dụng cụ', '🔧'], ['game', '🎮'], ['máy tính', '💻'], ['laptop', '💻'], ['giày', '👟']
]
const categoryIcon = (name = '') => (CATEGORY_ICONS.find(([k]) => name.toLowerCase().includes(k)) || [, '🏷'])[1]
const SHORTCUTS = [
  ['🏬', 'Shoppi Mall', ['Search', { mall: true, title: 'Shoppi Mall' }]],
  ['🪙', 'Điểm danh nhận Xu', ['Coins']],
  ['🎡', 'Vòng quay', ['LuckySpin']],
  ['🎟', 'Kho Voucher', ['VoucherWallet']],
  ['⚡', 'Flash Sale', ['FlashSale']]
]

export function SearchBar({ navigation }) {
  const { top } = useSafeAreaInsets()
  return (
    <View style={{ backgroundColor: C.primary, paddingHorizontal: 12, paddingTop: top + 8, paddingBottom: 12 }}>
      <Row style={{ gap: 12 }}>
        <Pressable onPress={() => navigation.navigate('Search')}
                   style={{ flex: 1, flexDirection: 'row', alignItems: 'center', backgroundColor: 'white', borderRadius: 22, paddingHorizontal: 14, height: 42 }}>
          <Text style={{ fontSize: 15, marginRight: 8 }}>🔍</Text>
          <Text style={{ color: C.faint, flex: 1 }} numberOfLines={1}>Tìm sản phẩm trên Shoppi</Text>
          <Pressable onPress={() => navigation.navigate('ImageSearch')} hitSlop={10}
                     style={{ paddingLeft: 10, borderLeftWidth: 1, borderLeftColor: C.border }}><Text style={{ fontSize: 18 }}>📷</Text></Pressable>
        </Pressable>
        <Pressable onPress={() => navigation.navigate('Cart')} hitSlop={8}
                   style={{ width: 42, height: 42, borderRadius: 21, backgroundColor: 'rgba(255,255,255,0.18)', alignItems: 'center', justifyContent: 'center' }}>
          <Text style={{ fontSize: 20 }}>🛒</Text>
        </Pressable>
      </Row>
    </View>
  )
}

const TINTS = ['#fff1ec', '#fff6e0', '#eaf2ff', '#e7f7f3', '#f3ecff']

function SectionHead({ title, sub, action, onAction, color = C.primary }) {
  return (
    <Row style={{ justifyContent: 'space-between', paddingHorizontal: 14, marginBottom: 10 }}>
      <View style={{ flex: 1 }}>
        <Text style={{ color, fontWeight: '800', fontSize: 16, letterSpacing: 0.3 }}>{title}</Text>
        {sub ? <Text style={{ color: C.muted, fontSize: 11.5, marginTop: 1 }}>{sub}</Text> : null}
      </View>
      {action ? <Text onPress={onAction} style={{ color: C.primary, fontSize: 13, fontWeight: '500' }}>{action} ›</Text> : null}
    </Row>
  )
}

const block = { backgroundColor: 'white', marginHorizontal: 10, marginBottom: 10, borderRadius: 14, paddingVertical: 14, ...shadow }

export default function HomeScreen({ navigation }) {
  const [categories, setCategories] = useState([])
  const [flash, setFlash] = useState([])
  const [forYou, setForYou] = useState([])
  const [items, setItems] = useState([])
  const [page, setPage] = useState({ page: -1, totalPages: 1 })
  const [loading, setLoading] = useState(false)
  const [refreshing, setRefreshing] = useState(false)
  const [error, setError] = useState(null)

  const loadMore = useCallback(async (reset = false) => {
    if (loading || (!reset && page.page + 1 >= page.totalPages)) return
    setLoading(true)
    try {
      const next = reset ? 0 : page.page + 1
      const res = await get('/products/search', { sort: 'bestselling', page: next, size: 20 })
      setItems(old => (reset ? res.items : [...old, ...res.items]))
      setPage({ page: res.page, totalPages: res.totalPages })
      setError(null)
    } catch (e) {
      setError(errorText(e))
    } finally {
      setLoading(false)
    }
  }, [loading, page])

  const loadAll = useCallback(async () => {
    setRefreshing(true)
    await Promise.all([
      get('/categories/tree').then(setCategories).catch(() => {}),
      get('/products/flash-sale', { limit: 12 }).then(setFlash).catch(() => {}),
      // the trained recommendation model, as on the web home page (empty for a new buyer: the section hides)
      get('/buyer/recommendations/for-you').then(r => setForYou((r || []).slice(0, 12))).catch(() => setForYou([])),
      loadMore(true)
    ])
    setRefreshing(false)
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  useEffect(() => { loadAll() }, [loadAll])

  const header = (
    <View style={{ paddingTop: 10 }}>
      <View style={[block, { flexDirection: 'row', paddingHorizontal: 6 }]}>
        {SHORTCUTS.map(([glyph, label, target], i) => (
          <IconTile key={label} icon={glyph} label={label} tint={TINTS[i % TINTS.length]} onPress={() => navigation.navigate(...target)} />
        ))}
      </View>
      <HomePromos navigation={navigation} />
      {categories.length ? (
        <View style={block}>
          <SectionHead title="DANH MỤC" color={C.text} />
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingHorizontal: 8, gap: 4 }}>
            {categories.map((c, i) => (
              <Pressable key={c.id} onPress={() => navigation.navigate('Search', { categoryId: c.id, title: c.name })} style={{ width: 76, alignItems: 'center' }}>
                <View style={{ width: 54, height: 54, borderRadius: 18, backgroundColor: TINTS[i % TINTS.length], alignItems: 'center', justifyContent: 'center' }}>
                  <Text style={{ fontSize: 25 }}>{categoryIcon(c.name)}</Text>
                </View>
                <Text numberOfLines={2} style={{ fontSize: 11.5, textAlign: 'center', marginTop: 6, color: C.text }}>{c.name}</Text>
              </Pressable>
            ))}
          </ScrollView>
        </View>
      ) : null}
      {flash.length ? (
        <View style={block}>
          <SectionHead title="⚡ FLASH SALE" sub="Giá sốc trong khung giờ, số lượng có hạn" action="Xem tất cả" onAction={() => navigation.navigate('FlashSale')} />
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingHorizontal: 12, gap: 10 }}>
            {flash.map(p => {
              const sold = p.flashSaleStock ? Math.min(1, (p.flashSaleSold || 0) / p.flashSaleStock) : 0
              return (
                <Pressable key={p.id} onPress={() => navigation.navigate('Product', { id: p.id })} style={{ width: 112 }}>
                  <Img uri={p.thumbnailUrl} style={{ width: 112, height: 112, borderRadius: 10 }} />
                  {p.discountPercent ? <Text style={[styles.discount, { borderTopRightRadius: 10 }]}>-{p.discountPercent}%</Text> : null}
                  <Text style={{ color: C.primary, fontWeight: '700', textAlign: 'center', marginTop: 6 }}>{formatVnd(p.price)}</Text>
                  {p.flashSaleStock ? (
                    <View style={{ height: 16, borderRadius: 8, backgroundColor: '#ffd0c2', marginTop: 4, overflow: 'hidden', justifyContent: 'center' }}>
                      <View style={{ position: 'absolute', left: 0, top: 0, bottom: 0, width: `${Math.max(8, sold * 100)}%`, backgroundColor: C.primary }} />
                      <Text style={{ fontSize: 10, textAlign: 'center', color: 'white', fontWeight: '700' }}>
                        {sold >= 0.8 ? 'SẮP HẾT' : `ĐÃ BÁN ${p.flashSaleSold || 0}`}
                      </Text>
                    </View>
                  ) : null}
                </Pressable>
              )
            })}
          </ScrollView>
        </View>
      ) : null}
      {forYou.length ? (
        <View style={block}>
          <SectionHead title="✨ DÀNH RIÊNG CHO BẠN" sub="AI gợi ý theo những gì bạn đã xem và mua" />
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingHorizontal: 12, gap: 10 }}>
            {forYou.map(p => (
              <Pressable key={p.id} onPress={() => navigation.navigate('Product', { id: p.id })} style={{ width: 124 }}>
                <Img uri={p.thumbnailUrl} style={{ width: 124, height: 124, borderRadius: 10 }} />
                <Text numberOfLines={2} style={{ fontSize: 12, marginTop: 6, lineHeight: 16 }}>{p.name}</Text>
                <Text style={{ color: C.primary, fontWeight: '700', marginTop: 2 }}>{formatVnd(p.price)}</Text>
              </Pressable>
            ))}
          </ScrollView>
        </View>
      ) : null}
      <Row style={{ justifyContent: 'center', gap: 10, paddingVertical: 8 }}>
        <View style={{ height: 1, width: 40, backgroundColor: '#f5b9a9' }} />
        <Text style={{ color: C.primary, fontWeight: '800', letterSpacing: 0.6 }}>GỢI Ý HÔM NAY</Text>
        <View style={{ height: 1, width: 40, backgroundColor: '#f5b9a9' }} />
      </Row>
    </View>
  )

  return (
    <View style={styles.page}>
      <SearchBar navigation={navigation} />
      <FlatList data={items} numColumns={2} keyExtractor={p => String(p.id)} contentContainerStyle={{ paddingHorizontal: 5, paddingBottom: 12 }}
                ListHeaderComponent={header}
                ListEmptyComponent={refreshing ? null : <Empty text="Chưa có sản phẩm" error={error} onRetry={loadAll} />}
                refreshControl={<RefreshControl refreshing={refreshing} onRefresh={loadAll} />}
                onEndReached={() => loadMore()} onEndReachedThreshold={0.5}
                renderItem={({ item }) => <ProductCard p={item} onPress={() => navigation.navigate('Product', { id: item.id })} />} />
    </View>
  )
}
