<template>
  <section class="sc-card">
    <div class="sc-card-head">
      <h2 class="sc-card-title">📈 Dự Báo Doanh Thu (AI)</h2>
      <span class="sc-card-sub">30 ngày tới, từ doanh thu theo ngày và nhịp mua trong tuần của shop</span>
    </div>
    <div v-if="!f" class="sc-empty">Đang dự báo...</div>
    <div v-else-if="!f.enough" class="sc-empty">{{ f.message }}</div>
    <template v-else>
      <div class="kpis">
        <div class="kpi"><span>7 ngày tới</span><b>{{ formatVnd(f.next7) }}</b><small>7 ngày qua: {{ formatVnd(f.last7) }}</small></div>
        <div class="kpi">
          <span>30 ngày tới</span><b>{{ formatVnd(f.next30) }}</b>
          <small>khoảng {{ short(f.next30Low) }} – {{ short(f.next30High) }}
            <template v-if="f.changePercent != null"> · <em :class="f.changePercent >= 0 ? 'up' : 'down'">{{ f.changePercent >= 0 ? '▲' : '▼' }} {{ Math.abs(f.changePercent) }}%</em> so với 30 ngày qua</template>
          </small>
        </div>
        <div class="kpi"><span>Dự kiến cả tháng này</span><b>{{ formatVnd(f.monthProjected) }}</b><small>đã bán {{ formatVnd(f.monthSoFar) }} (tính đến hôm qua)</small></div>
      </div>

      <svg :viewBox="`0 0 ${W} ${H}`" class="chart" role="img" aria-label="Doanh thu thực tế và dự báo">
        <path :d="band" class="band" />
        <path :d="line(past)" class="past" />
        <path :d="line(future)" class="future" />
        <line :x1="x(past.length - 1)" :x2="x(past.length - 1)" y1="8" :y2="H - 18" class="today" />
        <text :x="x(past.length - 1) + 4" y="18" class="lbl">Hôm nay</text>
        <text x="4" :y="H - 4" class="lbl">{{ day(past[0]?.date) }}</text>
        <text :x="W - 4" :y="H - 4" class="lbl end">{{ day(future[future.length - 1]?.date) }}</text>
      </svg>
      <div class="legend"><span class="l past"></span>Thực tế 60 ngày qua <span class="l future"></span>Dự báo <span class="l band"></span>Khoảng 80%</div>

      <div class="foot">
        <span>Phương pháp: {{ f.method }}</span>
        <span v-if="f.weekdayIndex">· Ngày bán tốt nhất: <b>{{ bestDay }}</b></span>
        <span v-if="f.backtest" class="bt" :title="`Dự báo lại ${f.backtest.days} ngày vừa qua: dự báo ${formatVnd(f.backtest.forecast)}, thực tế ${formatVnd(f.backtest.actual)}`">
          · Kiểm tra lại {{ f.backtest.days }} ngày qua: sai {{ f.usedBaseline ? f.backtest.baselineWape : f.backtest.wape }}% theo ngày
          (mô hình {{ f.backtest.wape }}% / trung bình 28 ngày {{ f.backtest.baselineWape }}%)
        </span>
      </div>
    </template>
  </section>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { revenueForecast } from '../../api/analytics'
import { formatVnd } from '../../utils/format'

const W = 640, H = 170
const f = ref(null)
const DAYS = ['Thứ Hai', 'Thứ Ba', 'Thứ Tư', 'Thứ Năm', 'Thứ Sáu', 'Thứ Bảy', 'Chủ Nhật']

const past = computed(() => f.value?.history || [])
const future = computed(() => f.value?.forecast || [])
const max = computed(() => Math.max(1, ...past.value.map(p => p.value), ...future.value.map(p => p.high)))
const n = computed(() => past.value.length + future.value.length)
const x = (i) => 4 + (i / Math.max(1, n.value - 1)) * (W - 8)
const y = (v) => H - 20 - (v / max.value) * (H - 34)
const line = (pts) => {
  const off = pts === future.value ? past.value.length - 1 : 0
  const all = pts === future.value && past.value.length ? [past.value[past.value.length - 1], ...pts] : pts
  return all.map((p, i) => `${i ? 'L' : 'M'}${x(i + off).toFixed(1)},${y(p.value).toFixed(1)}`).join(' ')
}
const band = computed(() => {
  const off = past.value.length
  const top = future.value.map((p, i) => `${i ? 'L' : 'M'}${x(i + off).toFixed(1)},${y(p.high).toFixed(1)}`).join(' ')
  const bottom = [...future.value].reverse().map((p, i) => `L${x(off + future.value.length - 1 - i).toFixed(1)},${y(p.low).toFixed(1)}`).join(' ')
  return future.value.length ? `${top} ${bottom} Z` : ''
})
const bestDay = computed(() => {
  const w = f.value?.weekdayIndex
  return w ? DAYS[w.indexOf(Math.max(...w))] : ''
})
const day = (d) => (d ? new Date(d).toLocaleDateString('vi-VN', { day: '2-digit', month: '2-digit' }) : '')
const short = (v) => (v >= 1e6 ? (v / 1e6).toFixed(1).replace('.', ',') + ' tr' : formatVnd(v))

onMounted(async () => {
  try { f.value = (await revenueForecast()).data } catch { f.value = { enough: false, message: 'Không tải được dự báo' } }
})
</script>

<style scoped>
.kpis { display: grid; grid-template-columns: repeat(auto-fit, minmax(180px, 1fr)); gap: 12px; margin-bottom: 12px; }
.kpi { display: flex; flex-direction: column; gap: 2px; }
.kpi span { font-size: 13px; color: var(--color-text-muted); }
.kpi b { font-size: 20px; color: var(--color-primary); }
.kpi small { font-size: 12px; color: var(--color-text-faint); }
.up { color: #0a7d3b; font-style: normal; }
.down { color: #b42318; font-style: normal; }
.chart { width: 100%; height: auto; display: block; }
.past { fill: none; stroke: #2673dd; stroke-width: 1.8; }
.future { fill: none; stroke: var(--color-primary); stroke-width: 2; stroke-dasharray: 5 4; }
.band { fill: rgba(238, 77, 45, 0.12); stroke: none; }
.today { stroke: #bbb; stroke-dasharray: 2 3; }
.lbl { font-size: 10px; fill: #999; }
.lbl.end { text-anchor: end; }
.legend { display: flex; align-items: center; gap: 6px; font-size: 12px; color: var(--color-text-muted); margin-top: 4px; flex-wrap: wrap; }
.l { display: inline-block; width: 16px; height: 3px; margin-left: 10px; }
.l.past { background: #2673dd; }
.l.future { background: var(--color-primary); }
.l.band { background: rgba(238, 77, 45, 0.2); height: 8px; }
.foot { font-size: 12px; color: var(--color-text-faint); margin-top: 8px; line-height: 1.6; }
</style>
