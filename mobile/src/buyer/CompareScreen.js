import React, { useEffect, useState } from 'react'
import { Pressable, ScrollView, Text, View } from 'react-native'
import { get, errorText } from '../api'
import { compact, formatVnd } from '../format'
import { Button, C, Empty, Img, Loading, styles } from '../ui'
import { compareStore, useCompare } from './compare'

// "So sánh sản phẩm" (as on the web): one column per product, the best cell of each row highlighted
const ROWS = [
  ['Giá', 'price', p => formatVnd(p.price) + (p.flashSale ? ' ⚡' : '') + (p.wholesale ? '\nCó giá sỉ' : '')],
  ['Đánh giá', 'rating', p => (p.ratingCount ? `${Number(p.ratingAvg).toFixed(1)}★ (${p.ratingCount})` : 'Chưa có')],
  ['Đã bán', 'sold', p => compact(p.soldCount)],
  ['Khen', null, p => (p.pros.length ? p.pros.join('\n') : '—')],
  ['Chê', null, p => (p.cons.length ? p.cons.join('\n') : '—')],
  ['Vận chuyển', null, p => (p.freeShipping ? 'Freeship' : 'Tính phí') + (p.preOrder ? `\nĐặt trước ${p.preOrderDays} ngày` : '')],
  ['Đổi trả', 'returnDays', p => (p.returnDays ? `${p.returnDays} ngày` : 'Không')],
  ['Shop', null, p => p.shopName + (p.shopRating ? `\n${p.shopRating}★` : '')]
]
const COL = 150

export default function CompareScreen({ route, navigation }) {
  const picked = useCompare()
  const ids = route.params?.ids || picked.map(p => p.id)
  const key = ids.join(',')
  const [state, setState] = useState({ data: null, error: null })

  useEffect(() => {
    if (ids.length < 2) return
    setState({ data: null, error: null })
    get(`/products/compare?ids=${key}`).then(data => setState({ data, error: null })).catch(e => setState({ data: null, error: errorText(e) }))
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key])

  if (ids.length < 2) return <Empty text={'Chọn ít nhất 2 sản phẩm: bấm "⇄ So sánh" ở trang sản phẩm.'} />
  if (state.error) return <Empty error={state.error} />
  const d = state.data
  if (!d) return <Loading />

  const remove = (id) => {
    compareStore.remove(id)
    navigation.setParams({ ids: ids.filter(x => x !== id) })
  }
  return (
    <ScrollView style={styles.page}>
      <View style={[styles.card, { backgroundColor: C.primarySoft }]}>
        <Text style={{ color: C.primary, fontWeight: '600' }}>✨ {d.source === 'ai' ? 'AI nhận xét' : 'Nhận xét nhanh'}</Text>
        <Text style={{ marginTop: 6, lineHeight: 20 }}>{d.verdict}</Text>
        {!d.sameCategory ? <Text style={[styles.muted, { marginTop: 6 }]}>Các sản phẩm khác ngành hàng, chỉ nên tham khảo.</Text> : null}
      </View>
      <ScrollView horizontal style={{ backgroundColor: 'white' }}>
        <View>
          <View style={{ flexDirection: 'row' }}>
            <View style={{ width: 80 }} />
            {d.products.map(p => (
              <View key={p.id} style={{ width: COL, padding: 8 }}>
                <Pressable onPress={() => navigation.navigate('Product', { id: p.id })}>
                  <Img uri={p.thumbnailUrl} style={{ width: COL - 16, height: COL - 16 }} />
                  <Text numberOfLines={2} style={{ fontSize: 12, marginTop: 4 }}>{p.name}</Text>
                </Pressable>
                <Text onPress={() => remove(p.id)} style={{ color: C.muted, fontSize: 12, marginTop: 4 }}>✕ Bỏ</Text>
              </View>
            ))}
          </View>
          {ROWS.map(([label, best, show]) => (
            <View key={label} style={{ flexDirection: 'row', borderTopWidth: 1, borderTopColor: C.border }}>
              <Text style={{ width: 80, padding: 8, color: C.muted, backgroundColor: C.bg, fontSize: 13 }}>{label}</Text>
              {d.products.map(p => {
                const win = best && d.best[best] === p.id
                return (
                  <Text key={p.id} style={{ width: COL, padding: 8, fontSize: 13, backgroundColor: win ? C.primarySoft : 'white',
                    color: label === 'Khen' ? C.green : label === 'Chê' ? C.danger : label === 'Giá' ? C.primary : C.text }}>{show(p)}</Text>
                )
              })}
            </View>
          ))}
          {(d.specRows || []).length ? (
            <Text style={{ padding: 8, fontWeight: '600', color: C.muted, backgroundColor: C.bg, borderTopWidth: 1, borderTopColor: C.border }}>Thông số kỹ thuật</Text>
          ) : null}
          {(d.specRows || []).map(r => (
            <View key={r.key} style={{ flexDirection: 'row', borderTopWidth: 1, borderTopColor: C.border }}>
              <Text style={{ width: 80, padding: 8, color: C.muted, backgroundColor: C.bg, fontSize: 13 }}>{r.label}</Text>
              {d.products.map((p, i) => (
                <Text key={p.id} style={{ width: COL, padding: 8, fontSize: 13, backgroundColor: r.best === p.id ? C.primarySoft : 'white' }}>{r.values[i] ?? '—'}</Text>
              ))}
            </View>
          ))}
        </View>
      </ScrollView>
      <Text style={[styles.muted, { padding: 12 }]}>Ô tô màu là tốt nhất theo tiêu chí đó. Khen/chê tổng hợp từ đánh giá của người mua.</Text>
      <Button title="Xóa danh sách so sánh" kind="ghost" style={{ marginHorizontal: 12, marginBottom: 20 }} onPress={() => { compareStore.clear(); navigation.goBack() }} />
    </ScrollView>
  )
}
