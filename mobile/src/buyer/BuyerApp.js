import React from 'react'
import { Text } from 'react-native'
import { createNativeStackNavigator } from '@react-navigation/native-stack'
import { createBottomTabNavigator } from '@react-navigation/bottom-tabs'
import { useAuth } from '../auth'
import { C, Loading, tabIcon, TAB_OPTIONS, STACK_OPTIONS } from '../ui'
import LoginScreen from '../common/LoginScreen'
import NotificationsScreen from '../common/NotificationsScreen'
import { usePushNotifications } from '../push'
import { ChatListScreen, ChatThreadScreen } from '../common/Chat'
import HomeScreen from './HomeScreen'
import SearchScreen, { ImageSearchScreen } from './SearchScreen'
import ProductScreen from './ProductScreen'
import ShopScreen from './ShopScreen'
import CartScreen from './CartScreen'
import CheckoutScreen from './CheckoutScreen'
import OrdersScreen, { OrderDetailScreen, ReviewScreen } from './OrdersScreen'
import AddressesScreen, { AddressFormScreen } from './AddressesScreen'
import LuckySpinScreen from './LuckySpinScreen'
import ReferralScreen from './ReferralScreen'
import CompareScreen from './CompareScreen'
import VideosScreen from './VideosScreen'
import ReturnRequestScreen from './ReturnScreens'
import ChangePasswordScreen from '../common/ChangePasswordScreen'
import { CampaignScreen, FlashSaleScreen, PaymentScreen } from './MoreScreens'
import { HelpCenterScreen, NewTicketScreen, PoliciesScreen, PolicyScreen, TicketScreen } from '../common/SupportScreens'
import SecurityScreen from '../common/SecurityScreen'
import MailboxScreen, { MailDetailScreen } from '../common/MailboxScreen'
import AccountScreen, { AIChatScreen, CoinsScreen, FollowingScreen, LikesScreen, PriceWatchesScreen, VoucherWalletScreen, WalletScreen } from './AccountScreens'

const Stack = createNativeStackNavigator()
const Tab = createBottomTabNavigator()

// notification links are web routes: '/orders/12', '/products/5', '/shops/3'
function openLink(link) {
  const m = /^\/(orders|products|shops)\/(\d+)/.exec(link || '')
  if (!m) {
    const t = /^\/help\/tickets\/(\d+)/.exec(link || '')
    if (t) return ['Ticket', { id: Number(t[1]) }]
    const c = /^\/campaigns\/([\w-]+)/.exec(link || '')
    if (c) return ['Campaign', { slug: c[1] }]
    const pay = /^\/payment\/([\w-]+)/.exec(link || '')
    if (pay) return ['Payment', { code: pay[1] }]
    return link?.startsWith('/account/vouchers') ? ['VoucherWallet'] : link?.startsWith('/account/coins') ? ['Coins'] : null
  }
  return [{ orders: 'OrderDetail', products: 'Product', shops: 'Shop' }[m[1]], { id: Number(m[2]) }]
}

// a tapped push notification without its own screen opens the notifications tab
const PUSH_FALLBACK = ['Tabs', { screen: 'Notifications' }]

const icon = tabIcon

function Tabs() {
  return (
    <Tab.Navigator screenOptions={TAB_OPTIONS}>
      <Tab.Screen name="Home" component={HomeScreen} options={{ title: 'Trang chủ', headerShown: false, tabBarIcon: icon('🏠') }} />
      <Tab.Screen name="Videos" component={VideosScreen} options={{ title: 'Video', headerShown: false, tabBarIcon: icon('▶️') }} />
      <Tab.Screen name="Notifications" options={{ title: 'Thông báo', tabBarIcon: icon('🔔') }}>
        {(props) => <NotificationsScreen {...props} openLink={openLink} />}
      </Tab.Screen>
      <Tab.Screen name="Chats" options={{ title: 'Tin nhắn', tabBarIcon: icon('💬') }}>
        {(props) => <ChatListScreen {...props} side="buyer" />}
      </Tab.Screen>
      <Tab.Screen name="Account" component={AccountScreen} options={{ title: 'Tôi', headerShown: false, tabBarIcon: icon('👤') }} />
    </Tab.Navigator>
  )
}

export default function BuyerApp() {
  const { ready, user } = useAuth()
  usePushNotifications(!!user, openLink, PUSH_FALLBACK)
  if (!ready) return <Loading />
  if (!user) return <LoginScreen title="Shoppi" subtitle="Mua sắm online – Sàn TMĐT tích hợp AI" />
  return (
    <Stack.Navigator screenOptions={STACK_OPTIONS}>
      <Stack.Screen name="Tabs" component={Tabs} options={{ headerShown: false }} />
      <Stack.Screen name="Search" component={SearchScreen} options={{ title: 'Tìm kiếm' }} />
      <Stack.Screen name="ImageSearch" component={ImageSearchScreen} options={{ title: 'Tìm bằng hình ảnh' }} />
      <Stack.Screen name="Product" component={ProductScreen} options={{ title: 'Chi tiết sản phẩm' }} />
      <Stack.Screen name="Shop" component={ShopScreen} options={{ title: 'Shop' }} />
      <Stack.Screen name="Cart" component={CartScreen} options={{ title: 'Giỏ hàng' }} />
      <Stack.Screen name="Checkout" component={CheckoutScreen} options={{ title: 'Thanh toán' }} />
      <Stack.Screen name="Orders" component={OrdersScreen} options={{ title: 'Đơn mua' }} />
      <Stack.Screen name="OrderDetail" component={OrderDetailScreen} options={{ title: 'Thông tin đơn hàng' }} />
      <Stack.Screen name="Review" component={ReviewScreen} options={{ title: 'Đánh giá sản phẩm' }} />
      <Stack.Screen name="Addresses" component={AddressesScreen} options={{ title: 'Địa chỉ của tôi' }} />
      <Stack.Screen name="AddressForm" component={AddressFormScreen} options={{ title: 'Địa chỉ mới' }} />
      <Stack.Screen name="VoucherWallet" component={VoucherWalletScreen} options={{ title: 'Kho Voucher' }} />
      <Stack.Screen name="Coins" component={CoinsScreen} options={{ title: 'Shoppi Xu' }} />
      <Stack.Screen name="ReturnRequest" component={ReturnRequestScreen} options={{ title: 'Trả hàng/Hoàn tiền' }} />
      <Stack.Screen name="ChangePassword" component={ChangePasswordScreen} options={{ title: 'Đổi mật khẩu' }} />
      <Stack.Screen name="LuckySpin" component={LuckySpinScreen} options={{ title: 'Vòng quay may mắn' }} />
      <Stack.Screen name="Referral" component={ReferralScreen} options={{ title: 'Mời bạn bè' }} />
      <Stack.Screen name="Compare" component={CompareScreen} options={{ title: 'So sánh sản phẩm' }} />
      <Stack.Screen name="Wallet" component={WalletScreen} options={{ title: 'Ví ShoppiPay' }} />
      <Stack.Screen name="Likes" component={LikesScreen} options={{ title: 'Đã thích' }} />
      <Stack.Screen name="PriceWatches" component={PriceWatchesScreen} options={{ title: 'Theo dõi giá' }} />
      <Stack.Screen name="Following" component={FollowingScreen} options={{ title: 'Shop đang theo dõi' }} />
      <Stack.Screen name="AIChat" component={AIChatScreen} options={{ title: '🤖 Trợ lý mua sắm AI' }} />
      <Stack.Screen name="Payment" component={PaymentScreen} options={{ title: 'Thanh toán' }} />
      <Stack.Screen name="FlashSale" component={FlashSaleScreen} options={{ title: '⚡ Shoppi Flash Sale' }} />
      <Stack.Screen name="Campaign" component={CampaignScreen} options={{ title: 'Chương trình' }} />
      <Stack.Screen name="HelpCenter" component={HelpCenterScreen} options={{ title: 'Trung tâm hỗ trợ' }} />
      <Stack.Screen name="NewTicket" component={NewTicketScreen} options={{ title: 'Gửi yêu cầu hỗ trợ' }} />
      <Stack.Screen name="Ticket" component={TicketScreen} options={{ title: 'Yêu cầu hỗ trợ' }} />
      <Stack.Screen name="Policies" component={PoliciesScreen} options={{ title: 'Chính sách Shoppi' }} />
      <Stack.Screen name="Policy" component={PolicyScreen} options={({ route }) => ({ title: route.params?.title || 'Chính sách' })} />
      <Stack.Screen name="Mailbox" component={MailboxScreen} options={{ title: 'Hộp thư Shoppi' }} />
      <Stack.Screen name="MailDetail" component={MailDetailScreen} options={{ title: 'Email' }} />
      <Stack.Screen name="Security" component={SecurityScreen} options={{ title: 'Bảo mật tài khoản' }} />
      <Stack.Screen name="ChatThread" options={({ route }) => ({ title: route.params?.title || 'Chat' })}>
        {(props) => <ChatThreadScreen {...props} side="buyer" />}
      </Stack.Screen>
    </Stack.Navigator>
  )
}
