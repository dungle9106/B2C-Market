<template>
  <div>
    <AppHeader />
    <div class="container page">
      <div class="shopee-section box" :class="{ reading: !!current }">
        <aside class="list-pane">
          <div class="list-head">
            <h1>📬 Hộp thư Shoppi</h1>
            <button v-if="unreadCount" type="button" class="link" @click="readAll">Đánh dấu đã đọc tất cả</button>
          </div>
          <div class="filters">
            <input v-model.trim="q" placeholder="Tìm theo tiêu đề..." @keyup.enter="load(0)" />
            <label class="chk"><input v-model="unreadOnly" type="checkbox" @change="load(0)" /> Chưa đọc</label>
          </div>
          <p v-if="error" class="err">{{ error }}</p>
          <p v-else-if="!loading && !items.length" class="empty">Chưa có email nào.</p>
          <button v-for="m in items" :key="m.id" type="button" class="mail" :class="{ unread: !m.read, active: current?.id === m.id }" @click="open(m)">
            <div class="m-top">
              <span class="m-type">{{ TYPE[m.type] || TYPE_PREFIX(m.type) }}</span>
              <span class="m-time">{{ formatDateTime(m.createdAt) }}</span>
            </div>
            <div class="m-subject">{{ m.subject }}</div>
            <div class="m-preview">{{ m.preview }}</div>
          </button>
          <div v-if="totalPages > 1" class="pager">
            <button type="button" :disabled="page === 0" @click="load(page - 1)">‹</button>
            <span>{{ page + 1 }} / {{ totalPages }}</span>
            <button type="button" :disabled="page + 1 >= totalPages" @click="load(page + 1)">›</button>
          </div>
        </aside>

        <section class="read-pane">
          <template v-if="current">
            <button type="button" class="link back" @click="current = null">‹ Quay lại</button>
            <h2>{{ current.subject }}</h2>
            <div class="meta">
              Gửi tới {{ current.to }} · {{ formatDateTime(current.createdAt) }}
              <span class="tag" :class="current.delivery === 'SENT' ? 'ok' : 'local'">
                {{ current.delivery === 'SENT' ? 'Đã gửi tới email thật' : 'Chỉ lưu trong Hộp thư Shoppi' }}
              </span>
            </div>
            <!-- no scripts, no same-origin: the e-mail can't touch the page; links open in a new tab -->
            <iframe class="body" sandbox="allow-popups allow-popups-to-escape-sandbox" :srcdoc="frame(current.html)" title="Nội dung email"></iframe>
          </template>
          <p v-else class="empty hint">Chọn một email để đọc.<br />Mọi email Shoppi gửi cho bạn (mã xác thực, đơn hàng, thông báo) đều có ở đây.</p>
        </section>
      </div>
    </div>
  </div>
</template>

<script setup>
import { ref, onMounted, computed } from 'vue'
import { useRoute } from 'vue-router'
import AppHeader from '../components/AppHeader.vue'
import { myMailbox, openMail, mailboxReadAll } from '../api/mailbox'
import { useNotificationStore } from '../stores/notifications'
import { formatDateTime } from '../utils/format'
import { extractError } from '../utils/apiError'

const TYPE = {
  VERIFY_EMAIL: 'Xác thực email', RESET_PASSWORD: 'Đặt lại mật khẩu', NEW_DEVICE_LOGIN: 'Bảo mật', PASSWORD_CHANGED: 'Bảo mật',
  BROADCAST: 'Thông báo', TEST: 'Thử nghiệm'
}
const TYPE_PREFIX = (t) => (t?.startsWith('ORDER_') ? 'Đơn hàng' : 'Hệ thống')

const route = useRoute()
const notifications = useNotificationStore()
const items = ref([])
const current = ref(null)
const q = ref('')
const unreadOnly = ref(false)
const page = ref(0)
const totalPages = ref(0)
const loading = ref(true)
const error = ref('')
const unreadCount = computed(() => notifications.mail)

async function load(p = 0) {
  loading.value = true
  error.value = ''
  try {
    const { data } = await myMailbox({ unread: unreadOnly.value, q: q.value, page: p })
    items.value = data.items
    page.value = data.page ?? p
    totalPages.value = data.totalPages
  } catch (e) {
    error.value = extractError(e)
  } finally {
    loading.value = false
  }
}

async function open(m) {
  try {
    current.value = (await openMail(m.id)).data
    if (!m.read) {
      m.read = true
      notifications.refresh()
    }
  } catch (e) {
    error.value = extractError(e)
  }
}

async function readAll() {
  await mailboxReadAll()
  items.value.forEach((m) => { m.read = true })
  notifications.refresh()
}

const frame = (html) => `<base target="_blank">${html || ''}`

onMounted(async () => {
  await load()
  if (route.query.id) open({ id: Number(route.query.id), read: false })
})
</script>

<style scoped>
.page { padding: 20px 0 40px; }
.box { display: grid; grid-template-columns: 360px minmax(0, 1fr); min-height: 600px; padding: 0; overflow: hidden; }
.list-pane { border-right: 1px solid var(--color-border, #eee); display: flex; flex-direction: column; }
.list-head { display: flex; justify-content: space-between; align-items: center; padding: 16px 16px 8px; gap: 8px; }
.list-head h1 { font-size: 18px; margin: 0; }
.filters { display: flex; gap: 8px; padding: 0 16px 10px; align-items: center; }
.filters input[type='text'], .filters input:not([type]) { flex: 1; padding: 7px 10px; border: 1px solid #ddd; border-radius: 4px; }
.chk { font-size: 13px; white-space: nowrap; display: flex; gap: 4px; align-items: center; }
.mail { text-align: left; background: none; border: 0; border-top: 1px solid #f2f2f2; padding: 10px 16px; cursor: pointer; }
.mail:hover { background: #fafafa; }
.mail.active { background: #fff5f2; }
.mail.unread .m-subject { font-weight: 700; }
.mail.unread .m-type::before { content: '●'; color: var(--color-primary, #ee4d2d); margin-right: 4px; }
.m-top { display: flex; justify-content: space-between; font-size: 12px; color: #888; }
.m-subject { font-size: 14px; margin: 3px 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.m-preview { font-size: 12px; color: #999; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.pager { display: flex; justify-content: center; gap: 10px; align-items: center; padding: 10px; font-size: 13px; }
.read-pane { padding: 18px 22px; display: flex; flex-direction: column; min-width: 0; }
.read-pane h2 { font-size: 18px; margin: 0 0 6px; }
.meta { font-size: 13px; color: #888; margin-bottom: 12px; display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.tag { padding: 2px 8px; border-radius: 10px; font-size: 12px; }
.tag.ok { background: #e8f7ee; color: #1a8a4a; }
.tag.local { background: #fff4e5; color: #b26a00; }
.body { flex: 1; width: 100%; min-height: 520px; border: 1px solid #eee; border-radius: 4px; background: #f5f5f5; }
.empty { color: #999; text-align: center; padding: 30px 16px; font-size: 14px; }
.hint { margin: auto; line-height: 1.7; }
.err { color: var(--color-danger, #d0011b); padding: 0 16px; font-size: 13px; }
.link { background: none; border: 0; color: var(--color-primary, #ee4d2d); cursor: pointer; font-size: 13px; padding: 0; }
.back { display: none; margin-bottom: 8px; }
@media (max-width: 760px) {
  .box { grid-template-columns: 1fr; }
  .box.reading .list-pane { display: none; }
  .box:not(.reading) .read-pane { display: none; }
  .back { display: inline; }
}
</style>
