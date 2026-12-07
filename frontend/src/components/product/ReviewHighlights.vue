<template>
  <div v-if="data && data.withComment" class="highlights">
    <div class="head">
      <span class="badge">✨ AI tóm tắt đánh giá</span>
      <span class="from">từ {{ data.reviews }} đánh giá{{ data.source === 'ai' ? '' : ' · phân tích theo khía cạnh' }}</span>
    </div>
    <p class="summary">{{ data.summary }}</p>
    <div class="cols">
      <div v-if="data.pros.length" class="col">
        <div class="col-title good">👍 Người mua khen</div>
        <div v-for="p in data.pros" :key="p.key" class="point">
          <div class="point-head"><span>{{ p.label }}</span><span class="count">{{ p.positive }} lượt</span></div>
          <div v-if="p.praise.length" class="quote">“{{ p.praise[0] }}”</div>
        </div>
      </div>
      <div v-if="data.cons.length" class="col">
        <div class="col-title bad">👎 Cần lưu ý</div>
        <div v-for="p in data.cons" :key="p.key" class="point">
          <div class="point-head"><span>{{ p.label }}</span><span class="count">{{ p.negative }} lượt</span></div>
          <div v-if="p.complaints.length" class="quote">“{{ p.complaints[0] }}”</div>
        </div>
      </div>
    </div>
    <div v-if="data.aspects.length" class="bars">
      <div v-for="a in data.aspects" :key="a.key" class="bar-row">
        <span class="bar-label">{{ a.label }}</span>
        <span class="bar"><span :style="{ width: a.positiveRate + '%' }"></span></span>
        <span class="bar-rate">{{ a.positiveRate }}% hài lòng</span>
      </div>
    </div>
    <div v-if="data.keywords.length" class="keywords">
      <span v-for="k in data.keywords" :key="k" class="kw">{{ k }}</span>
    </div>
  </div>
</template>

<script setup>
import { ref, watch } from 'vue'
import { reviewHighlights } from '../../api/reviews'

const props = defineProps({ productId: { type: Number, required: true } })
const data = ref(null)

watch(() => props.productId, async (id) => {
  data.value = null
  try {
    data.value = (await reviewHighlights(id)).data
  } catch { /* the reviews list still shows */ }
}, { immediate: true })
</script>

<style scoped>
.highlights { border: 1px solid #f3d6cc; background: linear-gradient(135deg, #fffaf8, #fff); border-radius: 4px; padding: 16px 20px; margin-bottom: 16px; }
.head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.badge { background: var(--color-primary); color: white; font-size: 12px; font-weight: 600; padding: 3px 10px; border-radius: 12px; }
.from { font-size: 12px; color: var(--color-text-faint); }
.summary { margin: 10px 0 12px; line-height: 1.6; font-size: 14px; }
.cols { display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: 16px; }
.col-title { font-weight: 600; font-size: 14px; margin-bottom: 6px; }
.col-title.good { color: #0a7d3b; }
.col-title.bad { color: #b42318; }
.point { padding: 6px 0; border-bottom: 1px dashed var(--color-border); font-size: 13px; }
.point:last-child { border-bottom: none; }
.point-head { display: flex; justify-content: space-between; }
.count { color: var(--color-text-faint); }
.quote { color: var(--color-text-muted); font-style: italic; margin-top: 2px; }
.bars { margin-top: 12px; display: grid; gap: 6px; }
.bar-row { display: grid; grid-template-columns: 160px 1fr 110px; align-items: center; gap: 10px; font-size: 13px; }
.bar { height: 6px; background: #eee; border-radius: 3px; overflow: hidden; }
.bar span { display: block; height: 100%; background: var(--color-primary); }
.bar-rate { color: var(--color-text-muted); font-size: 12px; }
.keywords { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 12px; }
.kw { font-size: 12px; border: 1px solid var(--color-border); border-radius: 12px; padding: 2px 10px; color: var(--color-text-muted); background: white; }
@media (max-width: 560px) { .bar-row { grid-template-columns: 110px 1fr 90px; } }
</style>
