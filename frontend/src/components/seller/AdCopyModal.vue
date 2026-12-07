<template>
  <div class="overlay" @click.self="$emit('close')">
    <div class="modal" role="dialog" aria-label="Viết nội dung quảng cáo">
      <div class="head">
        <h3>✍️ Viết quảng cáo: <span class="pname">{{ product.name }}</span></h3>
        <button type="button" class="x" aria-label="Đóng" @click="$emit('close')">×</button>
      </div>
      <div class="tabs">
        <button v-for="c in CHANNELS" :key="c.key" type="button" :class="{ on: channel === c.key }" @click="pick(c.key)">{{ c.label }}</button>
      </div>
      <p class="hint">{{ CHANNELS.find(c => c.key === channel).hint }}</p>

      <p v-if="loading" class="hint">Đang viết...</p>
      <p v-else-if="error" class="err">{{ error }}</p>
      <template v-else-if="data">
        <div v-for="(v, i) in data.variants" :key="i" class="variant">
          <div v-if="v.title" class="v-title">{{ v.title }}</div>
          <div v-if="v.body" class="v-body">{{ v.body }}</div>
          <button type="button" class="btn sm ghost" @click="copy(v, i)">{{ copied === i ? 'Đã chép ✓' : 'Sao chép' }}</button>
        </div>
        <details class="facts">
          <summary>Dựa trên dữ liệu thật của sản phẩm ({{ data.source === 'ai' ? 'viết bằng AI' : 'mẫu theo dữ liệu' }})</summary>
          <pre>{{ data.facts }}</pre>
        </details>
        <button type="button" class="btn sm" @click="load">Viết lại</button>
      </template>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { adCopy } from '../../api/ai'
import { extractError } from '../../utils/apiError'

const props = defineProps({ product: { type: Object, required: true } })
defineEmits(['close'])

const CHANNELS = [
  { key: 'SOCIAL', label: 'Bài đăng mạng xã hội', hint: 'Cho Facebook, Zalo, TikTok: có emoji và hashtag.' },
  { key: 'SHORT', label: 'Tiêu đề ngắn', hint: 'Tối đa 60 ký tự, dùng cho Flash Sale, quảng cáo, banner.' },
  { key: 'CHAT', label: 'Tin nhắn cho khách', hint: 'Gửi người theo dõi shop hoặc chào khách trong chat.' }
]
const channel = ref('SOCIAL')
const data = ref(null)
const loading = ref(false)
const error = ref('')
const copied = ref(-1)

async function load() {
  loading.value = true
  error.value = ''
  copied.value = -1
  try {
    data.value = (await adCopy({ productId: props.product.id, channel: channel.value })).data
  } catch (e) {
    error.value = extractError(e)
  } finally {
    loading.value = false
  }
}

function pick(c) {
  channel.value = c
  load()
}

async function copy(v, i) {
  await navigator.clipboard.writeText([v.title, v.body].filter(Boolean).join('\n'))
  copied.value = i
}

onMounted(load)
</script>

<style scoped>
.overlay { position: fixed; inset: 0; background: rgba(0, 0, 0, 0.45); display: flex; align-items: center; justify-content: center; z-index: 1000; padding: 16px; }
.modal { background: white; border-radius: 8px; width: min(640px, 100%); max-height: 90vh; overflow: auto; padding: 18px 20px; }
.head { display: flex; justify-content: space-between; align-items: flex-start; gap: 10px; }
.head h3 { margin: 0; font-size: 17px; }
.pname { color: var(--color-text-muted); font-weight: 400; }
.x { background: none; border: 0; font-size: 24px; cursor: pointer; line-height: 1; }
.tabs { display: flex; gap: 6px; margin: 14px 0 6px; flex-wrap: wrap; }
.tabs button { border: 1px solid var(--color-border); background: white; border-radius: 16px; padding: 5px 12px; cursor: pointer; font-size: 13px; }
.tabs button.on { border-color: var(--color-primary); color: var(--color-primary); background: #fff5f2; }
.hint { font-size: 13px; color: var(--color-text-muted); margin: 4px 0 10px; }
.err { color: var(--color-danger); font-size: 13px; }
.variant { border: 1px solid var(--color-border); border-radius: 6px; padding: 10px 12px; margin-bottom: 10px; }
.v-title { font-weight: 600; margin-bottom: 4px; }
.v-body { white-space: pre-line; font-size: 14px; line-height: 1.6; margin-bottom: 8px; }
.facts { font-size: 12px; color: var(--color-text-muted); margin: 6px 0 12px; }
.facts pre { white-space: pre-wrap; font-family: inherit; margin: 6px 0 0; }
</style>
