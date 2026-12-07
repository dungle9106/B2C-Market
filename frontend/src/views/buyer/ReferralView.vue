<template>
  <div>
    <AppHeader />
    <div class="container page">
      <div v-if="loading" class="shopee-section empty">Đang tải...</div>
      <p v-else-if="error" class="shopee-section empty">{{ error }}</p>
      <template v-else-if="data">
        <section class="hero">
          <h1>Mời bạn bè — cùng nhận Xu</h1>
          <p>
            Bạn nhận <b>{{ coins(data.inviterCoins) }} Xu</b>, bạn bè nhận <b>{{ coins(data.inviteeCoins) }} Xu</b>
            khi đơn hàng đầu tiên của bạn bè được giao thành công và qua {{ data.holdDays }} ngày đổi trả.
          </p>
          <div class="code-box">
            <div>
              <span class="label">Mã giới thiệu của bạn</span>
              <strong class="code">{{ data.code }}</strong>
            </div>
            <button type="button" class="btn light" @click="copy(data.code, 'mã')">Sao chép mã</button>
          </div>
          <div class="link-box">
            <input :value="data.link" readonly @focus="$event.target.select()" />
            <button type="button" class="btn light" @click="copy(data.link, 'link')">Sao chép link</button>
            <button v-if="canShare" type="button" class="btn light" @click="share">Chia sẻ</button>
          </div>
          <p v-if="copied" class="copied">Đã sao chép {{ copied }}!</p>
        </section>

        <section class="shopee-section stats">
          <div><b>{{ data.invited }}</b><span>Bạn đã mời</span></div>
          <div><b>{{ data.rewarded }}</b><span>Đã nhận thưởng</span></div>
          <div><b>{{ coins(data.coinsEarned) }}</b><span>Xu đã nhận</span></div>
        </section>

        <section class="shopee-section">
          <h2 class="sec-title">Cách thức</h2>
          <ol class="steps">
            <li>Gửi mã hoặc link cho bạn bè chưa có tài khoản Shoppi.</li>
            <li>Bạn bè đăng ký bằng link hoặc nhập mã ở ô "Mã giới thiệu".</li>
            <li>Đơn đầu tiên của bạn bè giao thành công, không trả hàng: cả hai cùng nhận Xu.</li>
          </ol>
          <p class="text-muted small">
            Tối đa {{ data.maxRewards }} lượt thưởng mỗi tài khoản. Không áp dụng khi tài khoản được mời trùng số điện thoại với bạn
            hoặc đơn đầu tiên không hoàn thành trong 90 ngày.
          </p>
        </section>

        <section class="shopee-section">
          <h2 class="sec-title">Bạn bè đã mời</h2>
          <p v-if="!data.friends.length" class="text-muted">Chưa có ai đăng ký bằng mã của bạn.</p>
          <table v-else class="friends">
            <thead><tr><th>Bạn bè</th><th>Ngày đăng ký</th><th>Trạng thái</th><th>Xu nhận</th></tr></thead>
            <tbody>
              <tr v-for="(f, i) in data.friends" :key="i">
                <td>{{ f.friend }}</td>
                <td>{{ formatDate(f.joinedAt) }}</td>
                <td>
                  <span class="status" :class="f.status">{{ STATUS[f.status] }}</span>
                  <div v-if="f.reason" class="text-muted small">{{ f.reason }}</div>
                </td>
                <td>{{ f.status === 'REWARDED' ? '+' + coins(f.coins) : '—' }}</td>
              </tr>
            </tbody>
          </table>
        </section>
      </template>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import AppHeader from '../../components/AppHeader.vue'
import { getMyReferrals } from '../../api/auth'

const STATUS = { PENDING: 'Chờ đơn đầu tiên', REWARDED: 'Đã nhận thưởng', REJECTED: 'Không đủ điều kiện' }
const data = ref(null)
const loading = ref(true)
const error = ref('')
const copied = ref('')
const canShare = typeof navigator !== 'undefined' && !!navigator.share

const coins = (n) => Number(n || 0).toLocaleString('vi-VN')
const formatDate = (s) => (s ? new Date(s).toLocaleDateString('vi-VN') : '')

async function copy(text, what) {
  try {
    await navigator.clipboard.writeText(text)
    copied.value = what
    setTimeout(() => { copied.value = '' }, 2000)
  } catch { /* clipboard blocked: the field can still be selected by hand */ }
}

function share() {
  navigator.share({
    title: 'Shoppi',
    text: `Đăng ký Shoppi bằng mã ${data.value.code} để nhận ${coins(data.value.inviteeCoins)} Xu!`,
    url: data.value.link
  }).catch(() => {})
}

onMounted(async () => {
  try {
    data.value = (await getMyReferrals()).data
  } catch {
    error.value = 'Không tải được thông tin mời bạn bè'
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.page { padding-top: 20px; padding-bottom: 40px; max-width: 900px; }
.empty { text-align: center; padding: 48px 16px; color: var(--color-text-muted); }
.hero { background: linear-gradient(135deg, #ee4d2d, #ff7337); color: white; border-radius: 4px; padding: 28px 24px; margin-bottom: 12px; }
.hero h1 { margin: 0 0 8px; font-size: 24px; }
.hero p { margin: 0 0 18px; line-height: 1.6; }
.code-box { display: flex; align-items: center; justify-content: space-between; gap: 12px; background: rgba(255, 255, 255, 0.15); border: 1px dashed rgba(255, 255, 255, 0.8); border-radius: 4px; padding: 12px 16px; }
.label { display: block; font-size: 13px; opacity: 0.9; }
.code { font-size: 26px; letter-spacing: 3px; }
.link-box { display: flex; gap: 8px; margin-top: 10px; flex-wrap: wrap; }
.link-box input { flex: 1; min-width: 200px; margin: 0; }
.copied { margin: 8px 0 0; font-size: 13px; }
.stats { display: grid; grid-template-columns: repeat(3, 1fr); text-align: center; }
.stats b { display: block; font-size: 22px; color: var(--color-primary); }
.stats span { font-size: 13px; color: var(--color-text-muted); }
.sec-title { font-size: 16px; margin: 0 0 10px; }
.steps { margin: 0 0 10px; padding-left: 20px; line-height: 1.8; }
.friends { width: 100%; border-collapse: collapse; font-size: 14px; }
.friends th, .friends td { text-align: left; padding: 10px 8px; border-bottom: 1px solid var(--color-border); }
.friends th { color: var(--color-text-muted); font-weight: 500; }
.status.PENDING { color: #b26b00; }
.status.REWARDED { color: #0a7d3b; }
.status.REJECTED { color: #d33; }
</style>
