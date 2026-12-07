// Buyer <-> shop chat. side = 'buyer' (/api/buyer/chats) or 'seller' (/api/seller/chats, the shop inbox)
import React, { useCallback, useEffect, useRef, useState } from 'react'
import { FlatList, KeyboardAvoidingView, Pressable, RefreshControl, ScrollView, Text, TextInput, View } from 'react-native'
import { get, post, errorText } from '../api'
import { formatDateTime, formatVnd } from '../format'
import { BottomBar, Button, C, Empty, Img, Loading, Row, styles, useLoad } from '../ui'

// "câu hỏi soạn sẵn": one tap sends it; the shop's AI assistant (if on) answers at once
const PRODUCT_QUESTIONS = ['Sản phẩm này còn hàng không shop?', 'Có những phân loại nào?', 'Bao lâu thì giao tới?', 'Sản phẩm có đổi trả không?', 'Mua nhiều có giảm giá không?']
const ORDER_QUESTIONS = ['Khi nào đơn của tôi được giao?', 'Đơn của tôi đang ở đâu?', 'Tôi muốn hủy đơn này', 'Shop kiểm tra giúp tôi đơn này nhé']
const BUYER_QUESTIONS = ['Sản phẩm còn hàng không shop?', 'Có những phân loại nào?', 'Bao lâu thì giao tới?', 'Shop có đổi trả không?', 'Shop đang có mã giảm giá nào?', 'Đơn hàng của tôi đến đâu rồi?']

const base = (side) => (side === 'seller' ? '/seller/chats' : '/buyer/chats')

export function ChatListScreen({ navigation, side }) {
  const { data, error, refreshing, refresh, reload } = useLoad(() => get(base(side)), [side])
  // new messages while the list is open
  useEffect(() => {
    const t = setInterval(() => reload(), 8000)
    return () => clearInterval(t)
  }, [reload])
  if (!data) return error ? <Empty error={error} onRetry={reload} /> : <Loading />
  return (
    <FlatList style={styles.page} data={data} keyExtractor={c => String(c.id)}
              refreshControl={<RefreshControl refreshing={refreshing} onRefresh={refresh} />}
              ListEmptyComponent={<Empty text={side === 'seller' ? 'Chưa có khách nào nhắn tin' : 'Chưa có cuộc trò chuyện nào. Bấm "Chat ngay" ở trang sản phẩm để hỏi shop.'} />}
              renderItem={({ item: c }) => (
                <Pressable onPress={() => navigation.navigate('ChatThread', { id: c.id, title: side === 'seller' ? c.buyerName : c.shopName })}
                           style={{ backgroundColor: 'white', padding: 14, borderBottomWidth: 1, borderBottomColor: C.border, flexDirection: 'row', gap: 12 }}>
                  <Img uri={side === 'seller' ? null : c.shopLogoUrl} style={{ width: 44, height: 44, borderRadius: 22 }} />
                  <View style={{ flex: 1 }}>
                    <Row style={{ justifyContent: 'space-between' }}>
                      <Text style={{ fontWeight: '600' }}>{side === 'seller' ? c.buyerName : c.shopName}</Text>
                      <Text style={{ fontSize: 11, color: C.faint }}>{formatDateTime(c.lastMessageAt)}</Text>
                    </Row>
                    <Row style={{ justifyContent: 'space-between', marginTop: 4 }}>
                      <Text numberOfLines={1} style={[styles.muted, { flex: 1 }]}>{c.lastMessage || 'Bắt đầu trò chuyện'}</Text>
                      {side === 'seller' && c.humanRequested ? <Text style={{ color: C.danger, fontSize: 11, marginRight: 6 }}>Cần người bán</Text> : null}
                      {c.unread ? <Text style={{ backgroundColor: C.primary, color: 'white', fontSize: 11, borderRadius: 9, paddingHorizontal: 6, overflow: 'hidden' }}>{c.unread}</Text> : null}
                    </Row>
                  </View>
                </Pressable>
              )} />
  )
}

export function ChatThreadScreen({ route, side }) {
  const { id } = route.params
  const [messages, setMessages] = useState(null)
  const [text, setText] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const last = useRef(0)
  const [conv, setConv] = useState(null)
  // the product / order the buyer came from: sent with the next message (the AI assistant answers about it)
  const [attach, setAttach] = useState(() => route.params?.product ? { kind: 'product', ...route.params.product }
    : route.params?.order ? { kind: 'order', ...route.params.order } : null)
  const [typing, setTyping] = useState(false)
  const typingTimer = useRef(null)

  const loadConv = useCallback(() => get(`${base(side)}/${id}`).then(setConv).catch(() => {}), [id, side])
  useEffect(() => { loadConv(); return () => clearTimeout(typingTimer.current) }, [loadConv])

  const poll = useCallback(async () => {
    try {
      const fresh = await get(`${base(side)}/${id}/messages`, last.current ? { after: last.current } : undefined)
      if (fresh.length) {
        last.current = fresh[fresh.length - 1].id
        setMessages(m => [...(m || []), ...fresh])
        const lastProduct = [...fresh].reverse().find(m => m.product)?.product
        setAttach(a => (a?.kind === 'product' && lastProduct?.id === a.id ? null : a))
        const other = side === 'seller' ? 'BUYER' : 'SHOP'
        if (fresh.some(m => m.senderSide === other)) setTyping(false)
        if (fresh.some(m => m.aiReply) || (side === 'seller' && fresh.some(m => m.senderSide === other))) loadConv()
        post(`${base(side)}/${id}/read`).catch(() => {})
      } else {
        setMessages(m => m || [])
      }
    } catch (e) {
      setError(errorText(e))
    }
  }, [id, side, loadConv])

  useEffect(() => {
    poll()
    const t = setInterval(poll, 4000)
    return () => clearInterval(t)
  }, [poll])

  async function send(content = text) {
    if (!content.trim()) return
    setBusy(true)
    try {
      const body = { content }
      if (attach?.kind === 'product') body.productId = attach.id
      if (attach?.kind === 'order') body.orderId = attach.id
      await post(`${base(side)}/${id}/messages`, body)
      setText('')
      setAttach(null)
      if (side === 'buyer' && conv?.aiActive) {
        setTyping(true)
        clearTimeout(typingTimer.current)
        typingTimer.current = setTimeout(() => setTyping(false), 20000)
      }
      if (side === 'seller') loadConv()
      await poll()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  // seller: AI drafts a reply to the buyer's last question
  async function suggest() {
    setBusy(true)
    try {
      const r = await post(`/seller/chats/${id}/suggest`)
      setText(r.answer || '')
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  // buyer: stop the assistant and talk to a person; seller: let the assistant answer again
  async function handoff(path) {
    setBusy(true)
    try {
      setConv(await post(path))
      setTyping(false)
      await poll()
    } catch (e) {
      setError(errorText(e))
    } finally {
      setBusy(false)
    }
  }

  const banner = side === 'buyer'
    ? (conv?.aiActive ? { text: '🤖 Trợ lý AI của shop đang trả lời bạn', action: '🙋 Gặp người bán', path: `/buyer/chats/${id}/handoff` }
      : conv?.humanRequested ? { text: '🙋 Đã báo người bán, shop sẽ trả lời bạn trực tiếp', human: true } : null)
    : (conv?.humanRequested ? { text: '🙋 Khách muốn gặp người bán, trợ lý AI đã dừng', action: 'Để AI trả lời tiếp', path: `/seller/chats/${id}/ai/resume`, human: true }
      : conv?.aiPaused ? { text: '🤖 Trợ lý AI tạm dừng vì bạn vừa trả lời', action: 'Bật lại', path: `/seller/chats/${id}/ai/resume` }
      : conv?.aiActive ? { text: '🤖 Trợ lý AI đang trả lời khách này' } : null)

  if (!messages) return error ? <Empty error={error} /> : <Loading />
  const mine = side === 'seller' ? 'SHOP' : 'BUYER'
  return (
    <KeyboardAvoidingView behavior="padding" style={styles.page} keyboardVerticalOffset={90}>
      {banner ? (
        <Row style={{ backgroundColor: banner.human ? '#fff4e5' : '#f3f0ff', paddingHorizontal: 12, paddingVertical: 8, gap: 8 }}>
          <Text style={{ flex: 1, fontSize: 12, color: banner.human ? '#a35a00' : '#4b3fa8' }}>{banner.text}</Text>
          {banner.action ? <Button title={banner.action} kind="ghost" small onPress={() => handoff(banner.path)} disabled={busy} /> : null}
        </Row>
      ) : null}
      <FlatList data={[...messages].reverse()} inverted keyExtractor={m => String(m.id)} contentContainerStyle={{ padding: 12 }}
                renderItem={({ item: m }) => {
                  const own = m.senderSide === mine
                  return (
                    <View style={{ alignItems: own ? 'flex-end' : 'flex-start', marginVertical: 4 }}>
                      <View style={{ maxWidth: '80%', backgroundColor: own ? '#ffe9e2' : m.aiReply ? '#f3f0ff' : 'white', borderRadius: 8, padding: 10 }}>
                        {m.aiReply ? <Text style={{ fontSize: 10, color: '#6b5bd2' }}>🤖 Trợ lý AI</Text> : m.autoReply ? <Text style={{ fontSize: 10, color: C.muted }}>Tự động trả lời</Text> : null}
                        {m.content ? <Text style={{ fontSize: 15 }}>{m.content}</Text> : null}
                        {m.imageUrl ? <Img uri={m.imageUrl} style={{ width: 180, height: 180, marginTop: 4 }} /> : null}
                        {m.product ? (
                          <Row style={{ gap: 8, marginTop: 4 }}>
                            <Img uri={m.product.thumbnailUrl} style={{ width: 40, height: 40 }} />
                            <View style={{ flex: 1 }}>
                              <Text numberOfLines={1}>{m.product.name}</Text>
                              <Text style={{ color: C.primary }}>{formatVnd(m.product.price)}</Text>
                            </View>
                          </Row>
                        ) : null}
                        {m.order ? <Text style={{ color: C.muted, marginTop: 4 }}>Đơn {m.order.code}</Text> : null}
                        <Text style={{ fontSize: 10, color: C.faint, marginTop: 4, alignSelf: 'flex-end' }}>{formatDateTime(m.createdAt)}</Text>
                      </View>
                    </View>
                  )
                }} />
      {typing ? <Text style={{ color: '#6b5bd2', fontStyle: 'italic', fontSize: 12, paddingHorizontal: 12, paddingBottom: 4 }}>🤖 Trợ lý AI đang trả lời...</Text> : null}
      {error ? <Text style={{ color: C.danger, paddingHorizontal: 12 }}>{error}</Text> : null}
      {attach ? (
        <Row style={{ backgroundColor: 'white', borderTopWidth: 1, borderTopColor: C.border, paddingHorizontal: 12, paddingVertical: 8, gap: 10 }}>
          {attach.kind === 'product' ? <Img uri={attach.thumbnailUrl} style={{ width: 40, height: 40, borderRadius: 4 }} /> : null}
          <View style={{ flex: 1 }}>
            <Text numberOfLines={1} style={{ fontSize: 13 }}>{attach.kind === 'product' ? attach.name : `Đơn hàng ${attach.code}`}</Text>
            <Text style={{ fontSize: 11, color: C.faint }}>{attach.kind === 'product' && attach.price ? formatVnd(attach.price) + ' · ' : ''}Đang hỏi về {attach.kind === 'product' ? 'sản phẩm' : 'đơn'} này, gửi kèm tin nhắn</Text>
          </View>
          <Pressable onPress={() => setAttach(null)} hitSlop={10}><Text style={{ fontSize: 18, color: C.faint }}>×</Text></Pressable>
        </Row>
      ) : null}
      {side === 'buyer' ? (
        <ScrollView horizontal showsHorizontalScrollIndicator={false} keyboardShouldPersistTaps="handled"
                    style={{ flexGrow: 0, backgroundColor: 'white' }} contentContainerStyle={{ gap: 6, paddingHorizontal: 10, paddingTop: 8 }}>
          {(attach?.kind === 'product' ? PRODUCT_QUESTIONS : attach?.kind === 'order' ? ORDER_QUESTIONS : BUYER_QUESTIONS).map(q => (
            <Pressable key={q} disabled={busy} onPress={() => send(q)}
                       style={{ borderWidth: 1, borderColor: C.border, borderRadius: 16, paddingHorizontal: 12, paddingVertical: 6 }}>
              <Text style={{ fontSize: 12, color: C.muted }}>{q}</Text>
            </Pressable>
          ))}
        </ScrollView>
      ) : null}
      <BottomBar>
        {side === 'seller' ? <Button title="✨ AI" kind="ghost" small onPress={suggest} disabled={busy} /> : null}
        <TextInput value={text} onChangeText={setText} placeholder="Nhập tin nhắn..." multiline
                   style={[styles.input, { flex: 1, maxHeight: 100 }]} placeholderTextColor={C.faint} />
        <Button title="Gửi" small onPress={() => send()} disabled={busy || !text.trim()} />
      </BottomBar>
    </KeyboardAvoidingView>
  )
}
