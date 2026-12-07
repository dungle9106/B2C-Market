import React from 'react'
import { RefreshControl, ScrollView, Share, Text, View } from 'react-native'
import { get } from '../api'
import { formatDay } from '../format'
import { Button, C, Empty, Loading, Row, styles, useLoad } from '../ui'

// "Mời bạn bè nhận Xu" (as on the web): the buyer's code and link, and the friends who signed up with it
const STATUS = { PENDING: ['Chờ đơn đầu tiên', '#b26b00'], REWARDED: ['Đã nhận thưởng', C.green], REJECTED: ['Không đủ điều kiện', C.danger] }
const coins = (n) => Number(n || 0).toLocaleString('vi-VN')

export default function ReferralScreen() {
  const { data, error, refreshing, refresh, reload } = useLoad(() => get('/buyer/referrals'))
  if (!data) return error ? <Empty error={error} onRetry={reload} /> : <Loading />

  const share = () => Share.share({
    message: `Đăng ký Shoppi bằng mã ${data.code} để nhận ${coins(data.inviteeCoins)} Xu khi đơn đầu tiên hoàn thành: ${data.link}`
  }).catch(() => {})

  return (
    <ScrollView style={styles.page} refreshControl={<RefreshControl refreshing={refreshing} onRefresh={refresh} />}>
      <View style={{ backgroundColor: C.primary, padding: 18 }}>
        <Text style={{ color: 'white', fontSize: 20, fontWeight: '700' }}>Mời bạn bè — cùng nhận Xu</Text>
        <Text style={{ color: 'white', marginTop: 6, lineHeight: 20 }}>
          Bạn nhận {coins(data.inviterCoins)} Xu, bạn bè nhận {coins(data.inviteeCoins)} Xu khi đơn đầu tiên của bạn bè giao thành công
          và qua {data.holdDays} ngày đổi trả.
        </Text>
        <View style={{ marginTop: 14, borderWidth: 1, borderStyle: 'dashed', borderColor: 'white', borderRadius: 6, padding: 12, alignItems: 'center' }}>
          <Text style={{ color: 'white', opacity: 0.9 }}>Mã giới thiệu của bạn</Text>
          <Text selectable style={{ color: 'white', fontSize: 28, fontWeight: '700', letterSpacing: 3 }}>{data.code}</Text>
        </View>
        <Button title="Chia sẻ mã cho bạn bè" kind="ghost" onPress={share} style={{ marginTop: 12, backgroundColor: 'white' }} />
      </View>

      <Row style={[styles.card, { justifyContent: 'space-around' }]}>
        {[[data.invited, 'Đã mời'], [data.rewarded, 'Nhận thưởng'], [coins(data.coinsEarned), 'Xu đã nhận']].map(([v, l]) => (
          <View key={l} style={{ alignItems: 'center' }}>
            <Text style={{ color: C.primary, fontSize: 20, fontWeight: '600' }}>{v}</Text>
            <Text style={styles.muted}>{l}</Text>
          </View>
        ))}
      </Row>

      <View style={styles.card}>
        <Text style={styles.label}>Bạn bè đã mời</Text>
        {!data.friends.length ? <Text style={styles.muted}>Chưa có ai đăng ký bằng mã của bạn.</Text> : null}
        {data.friends.map((f, i) => (
          <Row key={i} style={{ justifyContent: 'space-between', paddingVertical: 8, borderTopWidth: i ? 1 : 0, borderTopColor: C.border }}>
            <View style={{ flex: 1 }}>
              <Text>{f.friend}</Text>
              <Text style={styles.muted}>Đăng ký {formatDay(f.joinedAt)}{f.reason ? ` · ${f.reason}` : ''}</Text>
            </View>
            <View style={{ alignItems: 'flex-end' }}>
              <Text style={{ color: STATUS[f.status]?.[1] }}>{STATUS[f.status]?.[0]}</Text>
              {f.status === 'REWARDED' ? <Text style={{ color: C.primary }}>+{coins(f.coins)} Xu</Text> : null}
            </View>
          </Row>
        ))}
        <Text style={[styles.muted, { marginTop: 10 }]}>
          Tối đa {data.maxRewards} lượt thưởng. Không áp dụng khi trùng số điện thoại với bạn hoặc đơn đầu không hoàn thành trong 90 ngày.
        </Text>
      </View>
    </ScrollView>
  )
}
