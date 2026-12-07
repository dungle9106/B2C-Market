<template>
  <transition name="slide">
    <div v-if="visible" class="compare-bar">
      <div class="thumbs">
        <div v-for="p in compare.items" :key="p.id" class="thumb" :title="p.name">
          <img :src="p.thumbnailUrl || placeholder" alt="" />
          <button type="button" class="x" aria-label="Bỏ khỏi so sánh" @click="compare.remove(p.id)">×</button>
        </div>
        <div v-for="n in MAX_COMPARE - compare.items.length" :key="'e' + n" class="thumb empty">+</div>
      </div>
      <span class="hint">{{ compare.items.length < 2 ? 'Chọn thêm sản phẩm để so sánh' : `${compare.items.length} sản phẩm` }}</span>
      <button type="button" class="link" @click="compare.clear()">Xóa hết</button>
      <router-link :to="{ name: 'compare', query: { ids: compare.ids.join(',') } }" class="btn sm" :class="{ disabled: compare.items.length < 2 }">
        So sánh ngay
      </router-link>
    </div>
  </transition>
</template>

<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { useCompareStore, MAX_COMPARE } from '../../stores/compare'

const compare = useCompareStore()
const route = useRoute()
const placeholder = 'data:image/svg+xml;utf8,<svg xmlns="http://www.w3.org/2000/svg" width="40" height="40"><rect width="40" height="40" fill="%23eee"/></svg>'
const visible = computed(() => compare.items.length > 0 && route.name !== 'compare'
  && !route.path.startsWith('/seller') && !route.path.startsWith('/admin'))
</script>

<style scoped>
.compare-bar {
  position: fixed; left: 50%; transform: translateX(-50%); bottom: 16px; z-index: 40;
  display: flex; align-items: center; gap: 14px; background: white; border: 1px solid var(--color-border);
  box-shadow: 0 4px 18px rgba(0, 0, 0, 0.15); border-radius: 8px; padding: 10px 16px; max-width: calc(100vw - 24px);
}
:global(body.has-tabbar) .compare-bar { bottom: 72px; }
.thumbs { display: flex; gap: 6px; }
.thumb { position: relative; width: 44px; height: 44px; border: 1px solid var(--color-border); border-radius: 4px; }
.thumb img { width: 100%; height: 100%; object-fit: cover; border-radius: 4px; }
.thumb.empty { display: flex; align-items: center; justify-content: center; color: var(--color-text-faint); border-style: dashed; }
.x { position: absolute; top: -7px; right: -7px; width: 18px; height: 18px; border-radius: 50%; border: none; background: #555; color: white; font-size: 12px; line-height: 18px; cursor: pointer; padding: 0; }
.hint { font-size: 13px; color: var(--color-text-muted); white-space: nowrap; }
.link { background: none; border: none; color: var(--color-text-muted); cursor: pointer; font-size: 13px; }
.btn.disabled { pointer-events: none; opacity: 0.5; }
.slide-enter-active, .slide-leave-active { transition: transform 0.2s, opacity 0.2s; }
.slide-enter-from, .slide-leave-to { opacity: 0; transform: translate(-50%, 20px); }
@media (max-width: 560px) { .hint { display: none; } }
</style>
