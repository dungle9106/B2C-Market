<template>
  <BaseModal v-if="open" title="Xác nhận để tiếp tục" :width="c ? c.width + 48 : 358" @close="cancel">
    <div v-if="!c" class="loading" :style="{ width: '310px' }">{{ error || 'Đang tải...' }}</div>
    <template v-else>
      <div class="pic" :style="{ width: c.width + 'px', height: c.height + 'px' }">
        <img :src="c.image" alt="" draggable="false" class="bg" />
        <img :src="c.piece" alt="" draggable="false" class="piece"
             :style="{ top: c.pieceY + 'px', left: x + 'px', width: c.pieceSize + 'px', height: c.pieceSize + 'px' }" />
        <div v-if="state" class="flash" :class="state">{{ state === 'ok' ? '✓ Xác minh thành công' : message }}</div>
      </div>
      <div ref="track" class="track" :style="{ width: c.width + 'px' }" :class="state">
        <div class="fill" :style="{ width: x + KNOB / 2 + 'px' }"></div>
        <span class="label" :style="{ opacity: dragging || x > 0 ? 0 : 1 }">Kéo qua để hoàn thiện bức hình</span>
        <button type="button" class="knob" :style="{ left: x + 'px' }" aria-label="Kéo mảnh ghép"
                @pointerdown="onDown" @pointermove="onMove" @pointerup="onUp" @pointercancel="onUp">
          {{ state === 'ok' ? '✓' : state === 'ko' ? '✕' : '→' }}
        </button>
      </div>
      <div class="tools">
        <button type="button" class="link" title="Đổi hình khác" :disabled="busy" @click="load">↻ Đổi hình</button>
        <span class="text-muted">Kéo thanh trượt để mảnh ghép khớp vào chỗ trống</span>
      </div>
    </template>
  </BaseModal>
</template>

<script setup>
import { ref } from 'vue'
import BaseModal from '../BaseModal.vue'
import { getCaptcha, verifyCaptcha } from '../../api/auth'
import { extractError } from '../../utils/authForm'

// The knob and the piece move together: the knob's x on the track is the piece's x on the picture.
const KNOB = 44
const open = ref(false)
const c = ref(null)
const x = ref(0)
const dragging = ref(false)
const busy = ref(false)
const state = ref('')        // '' | ok | ko
const message = ref('')
const error = ref('')
let startX = 0, startAt = 0, trail = [], resolve = null, reject = null

/** Shows the puzzle; resolves with the token (null when the server has it turned off), rejects when closed. */
function ask() {
  open.value = true
  load()
  return new Promise((res, rej) => { resolve = res; reject = rej })
}
defineExpose({ ask })

async function load() {
  c.value = null
  error.value = ''
  state.value = ''
  x.value = 0
  try {
    const { data } = await getCaptcha()
    if (!data.enabled) return finish(null)
    c.value = data
  } catch (e) {
    error.value = extractError(e)
  }
}

function onDown(e) {
  if (busy.value || state.value) return
  e.currentTarget.setPointerCapture(e.pointerId)
  dragging.value = true
  startX = e.clientX - x.value
  startAt = performance.now()
  trail = [0]
}

function onMove(e) {
  if (!dragging.value) return
  const max = c.value.width - c.value.pieceSize
  x.value = Math.max(0, Math.min(max, e.clientX - startX))
  trail.push(Math.round(x.value))
}

async function onUp() {
  if (!dragging.value) return
  dragging.value = false
  if (x.value < 3) return (x.value = 0)
  busy.value = true
  try {
    const { data } = await verifyCaptcha({ id: c.value.id, x: x.value, durationMs: Math.round(performance.now() - startAt), trail: trail.slice(-60) })
    if (data.ok) {
      state.value = 'ok'
      setTimeout(() => finish(data.token), 500)
    } else {
      state.value = 'ko'
      message.value = data.message
      setTimeout(load, 900)   // one try per picture: a new one
    }
  } catch (e) {
    state.value = 'ko'
    message.value = extractError(e)
    setTimeout(load, 1200)
  } finally {
    busy.value = false
  }
}

function finish(token) {
  open.value = false
  resolve?.(token)
  resolve = reject = null
}

function cancel() {
  open.value = false
  reject?.(new Error('cancelled'))
  resolve = reject = null
}
</script>

<style scoped>
.loading { height: 160px; display: flex; align-items: center; justify-content: center; color: var(--color-text-muted); }
.pic { position: relative; overflow: hidden; border-radius: 4px; user-select: none; }
.bg { display: block; width: 100%; height: 100%; }
.piece { position: absolute; filter: drop-shadow(0 2px 4px rgba(0, 0, 0, 0.45)); pointer-events: none; }
.flash { position: absolute; left: 0; right: 0; bottom: 0; padding: 6px; text-align: center; font-size: 13px; color: white; }
.flash.ok { background: rgba(30, 140, 75, 0.85); }
.flash.ko { background: rgba(200, 40, 40, 0.85); }
.track { position: relative; height: 44px; margin-top: 12px; background: #f2f3f5; border: 1px solid #e3e5e8; border-radius: 4px; user-select: none; }
.track.ok .fill { background: #d4f2df; }
.track.ko .fill { background: #fbdcdc; }
.fill { position: absolute; left: 0; top: 0; bottom: 0; background: #ffe3dc; border-radius: 4px 0 0 4px; }
.label { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; padding-left: 44px; color: #555; font-size: 14px; transition: opacity 0.2s; }
.knob { position: absolute; top: -1px; width: 44px; height: 44px; border: none; border-radius: 4px; background: var(--color-primary); color: white; font-size: 20px; cursor: grab; touch-action: none; }
.knob:active { cursor: grabbing; }
.track.ok .knob { background: #1e8c4b; }
.track.ko .knob { background: #c82828; }
.tools { display: flex; align-items: center; gap: 12px; margin-top: 10px; font-size: 12px; }
.link { background: none; border: none; color: #2673dd; cursor: pointer; font-size: 13px; padding: 0; }
</style>
