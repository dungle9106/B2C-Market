import React, { useState } from 'react'
import { FlatList, Pressable, RefreshControl, ScrollView, Text, View } from 'react-native'
import { get, post } from '../api'
import { formatDateTime } from '../format'
import { Badge, C, Empty, Loading, Row, styles, Tabs, useLoad } from '../ui'

// "Hộp thư Shoppi": every e-mail the platform sent to this account (verification, orders, announcements),
// delivered to the real address through SMTP or kept here only.
const TABS = [{ key: 'ALL', label: 'Tất cả' }, { key: 'UNREAD', label: 'Chưa đọc' }]
const TYPE = { VERIFY_EMAIL: 'Xác thực', RESET_PASSWORD: 'Mật khẩu', NEW_DEVICE_LOGIN: 'Bảo mật', BROADCAST: 'Thông báo', TEST: 'Thử nghiệm' }
const typeLabel = (t) => TYPE[t] || (t?.startsWith('ORDER_') ? 'Đơn hàng' : 'Hệ thống')

export default function MailboxScreen({ navigation }) {
  const [tab, setTab] = useState('ALL')
  const { data, setData, error, refreshing, refresh, reload } = useLoad(
    () => get('/mailbox', { unread: tab === 'UNREAD', size: 50 }), [tab])

  function open(m) {
    if (!m.read) setData(d => ({ ...d, items: d.items.map(x => (x.id === m.id ? { ...x, read: true } : x)) }))
    navigation.navigate('MailDetail', { id: m.id })
  }

  return (
    <View style={styles.page}>
      <Tabs items={TABS} value={tab} onChange={setTab} />
      <Text onPress={async () => { await post('/mailbox/read-all'); reload() }} style={{ textAlign: 'right', color: '#2673dd', padding: 10 }}>
        Đánh dấu đã đọc tất cả
      </Text>
      {!data ? (error ? <Empty error={error} onRetry={reload} /> : <Loading />) : (
        <FlatList data={data.items} keyExtractor={m => String(m.id)} refreshControl={<RefreshControl refreshing={refreshing} onRefresh={refresh} />}
                  ListEmptyComponent={<Empty text="Chưa có email nào" />}
                  renderItem={({ item: m }) => (
                    <Pressable onPress={() => open(m)} style={{ backgroundColor: m.read ? 'white' : '#fff5f2', padding: 14, borderBottomWidth: 1, borderBottomColor: C.border }}>
                      <Row style={{ justifyContent: 'space-between' }}>
                        <Text style={{ fontSize: 12, color: C.primary }}>{m.read ? '' : '● '}{typeLabel(m.type)}</Text>
                        <Text style={{ fontSize: 11, color: C.faint }}>{formatDateTime(m.createdAt)}</Text>
                      </Row>
                      <Text numberOfLines={1} style={{ fontWeight: m.read ? '400' : '700', marginTop: 3 }}>{m.subject}</Text>
                      <Text numberOfLines={2} style={[styles.muted, { marginTop: 2 }]}>{m.preview}</Text>
                    </Pressable>
                  )} />
      )}
    </View>
  )
}

export function MailDetailScreen({ route }) {
  const { data, error, reload } = useLoad(() => get(`/mailbox/${route.params.id}`), [route.params.id])
  if (!data) return error ? <Empty error={error} onRetry={reload} /> : <Loading />
  return (
    <ScrollView style={styles.page} contentContainerStyle={{ padding: 14 }}>
      <View style={styles.card}>
        <Text style={{ fontSize: 17, fontWeight: '700' }}>{data.subject}</Text>
        <Text style={[styles.muted, { marginTop: 6 }]}>Gửi tới {data.to} · {formatDateTime(data.createdAt)}</Text>
        <View style={{ marginTop: 8, alignSelf: 'flex-start' }}>
          {data.delivery === 'SENT'
            ? <Badge text="Đã gửi tới email thật" color="#1a8a4a" bg="#e8f7ee" />
            : <Badge text="Chỉ lưu trong Hộp thư Shoppi" color="#b26a00" bg="#fff4e5" />}
        </View>
      </View>
      <View style={styles.card}>
        <Text selectable style={{ fontSize: 15, lineHeight: 23 }}>{data.text}</Text>
      </View>
    </ScrollView>
  )
}
