<template>
  <div>
    <AppHeader />
    <div class="container page">
      <div v-if="!wallet" class="shopee-section empty">{{ error || 'Đang tải...' }}</div>
      <template v-else>
        <div v-if="result" class="result" :class="result.success ? 'ok' : 'ko'">
          <b>{{ result.success ? 'Nạp tiền thành công' : 'Nạp tiền không thành công' }}</b>
          <span v-if="result.success"> · +{{ formatVnd(result.amount) }} qua VNPay<template v-if="result.bankCode"> ({{ result.bankCode }})</template>, mã GD {{ result.transactionNo || result.txnRef }}</span>
          <span v-else> · {{ result.message }}</span>
        </div>
        <section class="shopee-section balance">
          <span class="icon">💳</span>
          <div>
            <div class="caption">Số dư ví ShoppiPay</div>
            <div class="amount">{{ formatVnd(wallet.balance) }}</div>
          </div>
        </section>

        <section class="shopee-section">
          <h2>Nạp tiền</h2>
          <p v-if="wallet.vnpay" class="sandbox vnpay">Thanh toán qua cổng <b>VNPay</b>: bạn sẽ được chuyển sang trang VNPay (thẻ ATM nội địa, QR, thẻ quốc tế); số dư chỉ được cộng khi VNPay xác nhận.</p>
          <p v-else class="sandbox">Môi trường thử nghiệm: tiền nạp là mô phỏng, không trừ tiền thật (quản trị viên chưa cấu hình VNPay).</p>
          <div class="presets">
            <button v-for="v in PRESETS" :key="v" type="button" class="preset" :class="{ active: amount === v }" @click="amount = v">{{ formatVnd(v) }}</button>
          </div>
          <form class="topup" @submit.prevent="onTopUp">
            <input v-model.number="amount" type="number" :min="wallet.minTopUp" :max="wallet.maxTopUp" step="1000" placeholder="Số tiền muốn nạp" />
            <button type="submit" class="btn" :disabled="!amount || busy">{{ busy ? 'Đang xử lý...' : wallet.vnpay ? 'Nạp qua VNPay' : 'Nạp tiền' }}</button>
          </form>
          <p class="text-muted hint">Mỗi lần nạp từ {{ formatVnd(wallet.minTopUp) }} đến {{ formatVnd(wallet.maxTopUp) }}, số dư tối đa {{ formatVnd(wallet.maxBalance) }}.</p>
          <p v-if="error" class="error">{{ error }}</p>
        </section>

        <section class="shopee-section">
          <h2>Lịch sử giao dịch</h2>
          <p v-if="!history.items.length" class="text-muted">Chưa có giao dịch nào.</p>
          <div v-for="t in history.items" :key="t.id" class="line">
            <div>
              <div>{{ t.note }}</div>
              <small class="text-muted">{{ formatDateTime(t.createdAt) }}</small>
            </div>
            <b :class="t.amount > 0 ? 'plus' : 'minus'">{{ t.amount > 0 ? '+' : '-' }}{{ formatVnd(Math.abs(t.amount)) }}</b>
          </div>
          <PaginationBar :page="history.page" :total-pages="history.totalPages" @change="loadHistory" />
        </section>
      </template>
    </div>
    <AppFooter />
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppHeader from '../../components/AppHeader.vue'
import AppFooter from '../../components/AppFooter.vue'
import PaginationBar from '../../components/PaginationBar.vue'
import { myWallet, topUpWallet, topUpWalletVnpay, walletHistory } from '../../api/coins'
import { vnpayReturn } from '../../api/payments'
import { extractError } from '../../utils/apiError'
import { formatVnd, formatDateTime } from '../../utils/format'

const PRESETS = [50000, 100000, 200000, 500000, 1000000]

const wallet = ref(null)
const history = ref({ items: [], page: 0, totalPages: 0 })
const amount = ref(100000)
const busy = ref(false)
const error = ref('')
const result = ref(null)   // what VNPay answered, when coming back from it
const route = useRoute()
const router = useRouter()

async function loadHistory(page = 0) {
  const { data } = await walletHistory(page)
  history.value = data
}

async function onTopUp() {
  busy.value = true
  error.value = ''
  try {
    if (wallet.value.vnpay) {
      const { data } = await topUpWalletVnpay(amount.value)
      window.location.href = data.url   // off to VNPay; it sends the buyer back to /account/wallet/vnpay-return
      return
    }
    const { data } = await topUpWallet(amount.value)
    wallet.value = data
    await loadHistory()
  } catch (e) {
    error.value = extractError(e)
  } finally {
    busy.value = false
  }
}

// back from VNPay: the server checks the signature and credits the wallet (once) before the balance is read
async function confirmReturn() {
  if (!route.query.vnp_TxnRef) return
  try {
    const { data } = await vnpayReturn(route.query)
    result.value = data
  } catch (e) {
    result.value = { success: false, message: extractError(e) }
  }
  // a reload must not send the query again; replaceState keeps this page (and the result) instead of re-mounting it
  window.history.replaceState(window.history.state, '', router.resolve({ name: 'my-wallet' }).href)
}

onMounted(async () => {
  try {
    await confirmReturn()
    const { data } = await myWallet()
    wallet.value = data
    await loadHistory()
  } catch (e) {
    error.value = extractError(e)
  }
})
</script>

<style scoped>
.page { padding-top: 20px; padding-bottom: 40px; }
.empty { text-align: center; padding: 48px; }
h2 { font-size: 16px; font-weight: 500; margin: 0 0 12px; }
.balance { display: flex; align-items: center; gap: 16px; }
.icon { font-size: 40px; }
.caption { font-size: 13px; color: var(--color-text-muted); }
.amount { font-size: 30px; color: var(--color-primary); font-weight: 500; }
.sandbox { background: #fff8e6; color: #8a6100; font-size: 13px; padding: 8px 12px; border-radius: 3px; margin: 0 0 12px; }
.presets { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; }
.preset { background: white; border: 1px solid rgba(0, 0, 0, 0.09); padding: 8px 14px; border-radius: 2px; cursor: pointer; font-size: 14px; }
.preset.active { border-color: var(--color-primary); color: var(--color-primary); }
.topup { display: flex; gap: 8px; max-width: 420px; }
.topup input { margin: 0; flex: 1; min-width: 0; }
.hint { font-size: 12px; margin: 8px 0 0; }
.line { display: flex; justify-content: space-between; align-items: center; gap: 12px; padding: 10px 0; border-bottom: 1px dashed rgba(0, 0, 0, 0.09); font-size: 14px; }
.plus { color: var(--color-success); }
.minus { color: var(--color-primary); }
.error { color: #d33; font-size: 14px; }
.vnpay { background: #eaf3ff; color: #0b4a8b; }
.result { padding: 12px 16px; border-radius: 3px; margin-bottom: 12px; font-size: 14px; }
.result.ok { background: #e8f7ee; color: #1e7b45; }
.result.ko { background: #fdecec; color: #b42318; }
</style>
