<template>
  <div class="campaign">
    <div class="head">
      <div>
        <b>🤖 Chiến dịch giữ chân tự động</b>
        <span class="state" :class="{ on: c.enabled }">{{ c.enabled ? 'Đang bật · thứ Hai hằng tuần' : 'Đang tắt' }}</span>
      </div>
      <button type="button" class="btn sm" :disabled="running" @click="run">{{ running ? 'Đang chạy...' : 'Chạy ngay' }}</button>
    </div>
    <p class="desc">
      Người mua nguy cơ <b>cao</b> nhận voucher riêng: rủi ro càng cao, chi tiêu càng nhiều thì giảm càng sâu, mức tối đa và đơn tối thiểu
      theo giá trị đơn quen thuộc của họ, kèm sản phẩm mô hình gợi ý. <b>{{ c.holdoutPercent }}%</b> được giữ lại không gửi (nhóm đối chứng)
      để đo hiệu quả thật. Mỗi người tối đa 1 lần/30 ngày.
    </p>
    <div class="grid">
      <div class="box">
        <span>Đã nhận voucher</span>
        <b>{{ c.sent?.buyers ?? 0 }}</b>
        <small>{{ rateText(c.sent) }}</small>
      </div>
      <div class="box">
        <span>Nhóm đối chứng</span>
        <b>{{ c.holdout?.buyers ?? 0 }}</b>
        <small>{{ rateText(c.holdout) }}</small>
      </div>
      <div class="box" :class="{ good: c.uplift > 0, bad: c.uplift < 0 }">
        <span>Hiệu quả tăng thêm (uplift)</span>
        <b>{{ c.uplift == null ? '—' : (c.uplift > 0 ? '+' : '') + c.uplift + ' điểm %' }}</b>
        <small>{{ c.uplift == null ? 'Có kết quả sau 30 ngày kể từ lần gửi' : 'tỉ lệ quay lại: nhận voucher − đối chứng' }}</small>
      </div>
      <div class="box">
        <span>Đơn đã dùng voucher</span>
        <b>{{ c.used ?? 0 }}</b>
        <small>hạn dùng {{ c.offerDays }} ngày</small>
      </div>
    </div>
    <div v-if="c.lastRun" class="last">
      Lần chạy gần nhất {{ formatDateTime(c.lastRun.at) }}: {{ c.lastRun.candidates }} người nguy cơ cao,
      gửi {{ c.lastRun.sent }}, đối chứng {{ c.lastRun.holdout }}, bỏ qua {{ c.lastRun.skippedRecent }} người vừa nhận.
      <span v-if="c.lastRun.offers?.length"> Mức ưu đãi: {{ offerSummary }}.</span>
    </div>
    <p v-if="msg" class="msg">{{ msg }}</p>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { runWinbackCampaign, winbackCampaign } from '../../api/admin'
import { extractError } from '../../utils/apiError'
import { formatDateTime } from '../../utils/format'

const emit = defineEmits(['ran'])
const c = ref({})
const running = ref(false)
const msg = ref('')

const rateText = (g) => (g?.returnRate != null ? `${g.returnRate}% quay lại mua trong 30 ngày`
  : g?.buyers ? `${g.returnedSoFar} người đã quay lại (đang theo dõi)` : 'chưa có')
const offerSummary = computed(() => {
  const by = {}
  for (const o of c.value.lastRun?.offers || []) by[o.percent] = (by[o.percent] || 0) + o.buyers
  return Object.entries(by).map(([p, n]) => `${p}% cho ${n} người`).join(', ')
})

const load = () => winbackCampaign().then(({ data }) => { c.value = data }).catch(() => {})
async function run() {
  if (!confirm('Gửi voucher giữ chân cho người mua nguy cơ cao ngay bây giờ?')) return
  running.value = true
  msg.value = ''
  try {
    const { data } = await runWinbackCampaign()
    msg.value = `Đã gửi ${data.sent} voucher, ${data.holdout} người vào nhóm đối chứng.`
    await load()
    emit('ran')
  } catch (e) {
    msg.value = extractError(e)
  } finally {
    running.value = false
  }
}
onMounted(load)
</script>

<style scoped>
.campaign { border: 1px solid #e3d7fb; background: #faf7ff; border-radius: 6px; padding: 14px 16px; margin: 14px 0; }
.head { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.state { margin-left: 8px; font-size: 12px; color: var(--color-text-faint); }
.state.on { color: #0a7d3b; }
.desc { font-size: 13px; color: var(--color-text-muted); margin: 8px 0 12px; line-height: 1.6; }
.grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); gap: 10px; }
.box { background: white; border: 1px solid var(--color-border); border-radius: 4px; padding: 10px 12px; display: flex; flex-direction: column; gap: 2px; }
.box span { font-size: 12px; color: var(--color-text-muted); }
.box b { font-size: 20px; }
.box small { font-size: 11px; color: var(--color-text-faint); }
.box.good b { color: #0a7d3b; }
.box.bad b { color: #b42318; }
.last { margin-top: 10px; font-size: 13px; color: var(--color-text-muted); }
.msg { margin: 8px 0 0; font-size: 13px; color: #6941c6; }
</style>
