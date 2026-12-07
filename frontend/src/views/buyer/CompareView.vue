<template>
  <div>
    <AppHeader />
    <div class="container page">
      <h1 class="title">So sánh sản phẩm</h1>

      <div v-if="ids.length < 2" class="shopee-section empty">
        Chọn ít nhất 2 sản phẩm: bấm <strong>⇄ So sánh</strong> ở trang sản phẩm, hoặc hỏi Trợ lý AI "so sánh giúp mình...".
        <div><router-link to="/" class="btn sm">Tiếp tục mua sắm</router-link></div>
      </div>
      <div v-else-if="loading" class="shopee-section empty">Đang so sánh...</div>
      <p v-else-if="error" class="shopee-section empty">{{ error }}</p>

      <template v-else-if="data">
        <section class="verdict">
          <span class="badge">✨ {{ data.source === 'ai' ? 'AI nhận xét' : 'Nhận xét nhanh' }}</span>
          <p>{{ data.verdict }}</p>
          <p v-if="!data.sameCategory" class="warn">Các sản phẩm thuộc ngành hàng khác nhau, chỉ nên so sánh tham khảo.</p>
        </section>

        <div class="table-wrap">
          <table class="cmp">
            <thead>
              <tr>
                <th class="crit"></th>
                <th v-for="p in data.products" :key="p.id">
                  <button type="button" class="remove" title="Bỏ khỏi so sánh" @click="removeOne(p.id)">×</button>
                  <router-link :to="`/products/${p.id}`" class="prod">
                    <img :src="p.thumbnailUrl" alt="" />
                    <span class="name">{{ p.name }}</span>
                  </router-link>
                </th>
              </tr>
            </thead>
            <tbody>
              <tr>
                <td class="crit">Giá</td>
                <td v-for="p in data.products" :key="p.id" :class="{ best: data.best.price === p.id }">
                  <strong class="price">{{ formatVnd(p.price) }}</strong>
                  <s v-if="p.originalPrice" class="old">{{ formatVnd(p.originalPrice) }}</s>
                  <span v-if="p.flashSale" class="tag">Flash Sale</span>
                  <span v-if="p.wholesale" class="tag ghost">Có giá sỉ</span>
                </td>
              </tr>
              <tr>
                <td class="crit">Đánh giá</td>
                <td v-for="p in data.products" :key="p.id" :class="{ best: data.best.rating === p.id }">
                  <template v-if="p.ratingCount">{{ Number(p.ratingAvg).toFixed(1) }}★ <span class="muted">({{ p.ratingCount }})</span></template>
                  <span v-else class="muted">Chưa có</span>
                </td>
              </tr>
              <tr>
                <td class="crit">Đã bán</td>
                <td v-for="p in data.products" :key="p.id" :class="{ best: data.best.sold === p.id }">{{ formatCount(p.soldCount) }}</td>
              </tr>
              <!-- technical specifications: the best value of the numeric ones is highlighted -->
              <tr v-if="data.specRows && data.specRows.length" class="group-row"><td :colspan="data.products.length + 1">Thông số kỹ thuật</td></tr>
              <tr v-for="r in data.specRows || []" :key="r.key">
                <td class="crit">{{ r.label }}</td>
                <td v-for="(p, i) in data.products" :key="p.id" :class="{ best: r.best === p.id }">{{ r.values[i] ?? '—' }}</td>
              </tr>
              <tr>
                <td class="crit">Người mua khen</td>
                <td v-for="p in data.products" :key="p.id">
                  <span v-for="x in p.pros" :key="x" class="chip good">{{ x }}</span>
                  <span v-if="!p.pros.length" class="muted">—</span>
                </td>
              </tr>
              <tr>
                <td class="crit">Người mua chê</td>
                <td v-for="p in data.products" :key="p.id">
                  <span v-for="x in p.cons" :key="x" class="chip bad">{{ x }}</span>
                  <span v-if="!p.cons.length" class="muted">—</span>
                </td>
              </tr>
              <tr>
                <td class="crit">Vận chuyển</td>
                <td v-for="p in data.products" :key="p.id">
                  {{ p.freeShipping ? 'Freeship' : 'Tính phí' }} · từ {{ p.province || '—' }}
                  <div v-if="p.preOrder" class="muted">Đặt trước {{ p.preOrderDays }} ngày</div>
                </td>
              </tr>
              <tr>
                <td class="crit">Đổi trả</td>
                <td v-for="p in data.products" :key="p.id" :class="{ best: data.best.returnDays === p.id }">
                  {{ p.returnDays ? `${p.returnDays} ngày` : 'Không hỗ trợ' }}
                </td>
              </tr>
              <tr>
                <td class="crit">Phân loại</td>
                <td v-for="p in data.products" :key="p.id">{{ p.variants ? `${p.variants} lựa chọn` : 'Không' }}</td>
              </tr>
              <tr>
                <td class="crit">Shop</td>
                <td v-for="p in data.products" :key="p.id">
                  <router-link :to="`/shop/${p.shopId}`">{{ p.shopName }}</router-link>
                  <span v-if="p.shopMall" class="tag">Mall</span>
                  <div v-if="p.shopRating" class="muted">{{ p.shopRating }}★ dịch vụ</div>
                </td>
              </tr>
              <tr>
                <td class="crit"></td>
                <td v-for="p in data.products" :key="p.id">
                  <router-link :to="`/products/${p.id}`" class="btn sm block">Xem sản phẩm</router-link>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p class="muted small">Ô tô màu là tốt nhất theo tiêu chí đó. "Khen/chê" được tổng hợp từ nội dung đánh giá của người mua.</p>
      </template>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppHeader from '../../components/AppHeader.vue'
import { compareProducts } from '../../api/products'
import { useCompareStore } from '../../stores/compare'
import { formatVnd, formatCount } from '../../utils/format'
import { extractError } from '../../utils/authForm'

const route = useRoute()
const router = useRouter()
const compare = useCompareStore()
const ids = computed(() => String(route.query.ids || compare.ids.join(',')).split(',').map(Number).filter(Boolean))
const data = ref(null)
const loading = ref(false)
const error = ref('')

watch(ids, async (list) => {
  data.value = null
  error.value = ''
  if (list.length < 2) return
  loading.value = true
  try {
    data.value = (await compareProducts(list)).data
  } catch (e) {
    error.value = extractError(e)
  } finally {
    loading.value = false
  }
}, { immediate: true })

function removeOne(id) {
  compare.remove(id)
  router.replace({ query: { ids: ids.value.filter(x => x !== id).join(',') } })
}
</script>

<style scoped>
.page { padding-top: 20px; padding-bottom: 60px; }
.title { font-size: 20px; margin: 0 0 12px; }
.empty { text-align: center; padding: 48px 16px; color: var(--color-text-muted); }
.empty .btn { margin-top: 14px; }
.verdict { background: linear-gradient(135deg, #fffaf8, #fff); border: 1px solid #f3d6cc; border-radius: 4px; padding: 14px 18px; margin-bottom: 12px; }
.verdict p { margin: 8px 0 0; line-height: 1.6; }
.badge { background: var(--color-primary); color: white; font-size: 12px; font-weight: 600; padding: 3px 10px; border-radius: 12px; }
.warn { color: #8a5a00; font-size: 13px; }
.table-wrap { overflow-x: auto; background: white; box-shadow: var(--shadow-card); }
.cmp { width: 100%; border-collapse: collapse; min-width: 640px; table-layout: fixed; }
.cmp th, .cmp td { border: 1px solid var(--color-border); padding: 10px 12px; vertical-align: top; font-size: 14px; text-align: left; }
.cmp .crit { width: 130px; color: var(--color-text-muted); background: #fafafa; font-weight: 500; }
.cmp th { position: relative; font-weight: 400; }
.prod { display: flex; flex-direction: column; gap: 6px; color: var(--color-text); }
.prod img { width: 100%; max-width: 140px; aspect-ratio: 1; object-fit: cover; border-radius: 4px; }
.prod .name { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; font-size: 13px; }
.remove { position: absolute; top: 4px; right: 6px; border: none; background: none; font-size: 18px; color: var(--color-text-faint); cursor: pointer; }
.best { background: #fff4f1; box-shadow: inset 3px 0 0 var(--color-primary); }
.price { color: var(--color-primary); font-size: 16px; }
.old { color: var(--color-text-faint); font-size: 12px; margin-left: 6px; }
.tag { display: inline-block; font-size: 11px; background: var(--color-primary); color: white; padding: 0 5px; border-radius: 2px; margin-left: 4px; }
.tag.ghost { background: none; color: var(--color-primary); border: 1px solid var(--color-primary); }
.chip { display: inline-block; font-size: 12px; border-radius: 10px; padding: 1px 8px; margin: 0 4px 4px 0; }
.chip.good { background: #e8f6ee; color: #0a7d3b; }
.chip.bad { background: #fdecea; color: #b42318; }
.muted { color: var(--color-text-faint); font-size: 12px; }
.small { margin-top: 8px; }
.btn.block { display: block; text-align: center; }
.group-row td { background: #fafafa; font-weight: 600; font-size: 13px; color: var(--color-text-muted); }
</style>
