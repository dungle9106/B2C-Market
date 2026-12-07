<template>
  <div v-if="loadError" class="sc-card sc-empty">{{ loadError }}</div>

  <form v-else-if="ready" class="sc-form" novalidate @submit.prevent="onSubmit">
    <!-- moderation: why this product isn't visible, and what to fix -->
    <div v-if="moderation && moderation.moderationStatus !== 'APPROVED'" class="mod-banner" :class="moderation.moderationStatus">
      <strong>{{ { PENDING: 'Sản phẩm đang chờ Shoppi duyệt', REJECTED: 'Sản phẩm chưa được duyệt', REMOVED: 'Sản phẩm đã bị gỡ do vi phạm chính sách' }[moderation.moderationStatus] }}</strong>
      <template v-if="moderation.moderationReason"> – {{ moderation.violationLabel ? moderation.violationLabel + ': ' : '' }}{{ moderation.moderationReason }}</template>
      <div v-if="moderation.moderationStatus !== 'PENDING'" class="mod-hint">Sửa lại nội dung bên dưới, lưu, rồi bấm "Gửi duyệt lại" trong danh sách sản phẩm.</div>
    </div>
    <!-- ===== basic info ===== -->
    <section class="sc-card">
      <div class="sc-card-head">
        <h2 class="sc-card-title">{{ isEdit ? 'Sửa sản phẩm' : 'Thông tin cơ bản' }}</h2>
      </div>

      <label>Hình ảnh sản phẩm <span class="req">*</span> <span class="hint">Ảnh đầu tiên là ảnh bìa · tối đa 9 ảnh, mỗi ảnh ≤ 5MB</span></label>
      <MediaUploader v-model="form.imageUrls" :max="9" allow-url cover-label="Ảnh bìa" />

      <label class="mt">Video sản phẩm <span class="hint">MP4/WEBM ≤ 30MB (tùy chọn)</span></label>
      <MediaUploader v-model="videoList" kind="video" :max="1" add-label="Thêm video" />

      <label class="mt">Tên sản phẩm <span class="req">*</span></label>
      <div class="counter-wrap">
        <input v-model="form.name" maxlength="120" placeholder="Tên sản phẩm + Thương hiệu + Model + Thông số kỹ thuật" />
        <span class="counter">{{ form.name.length }}/120</span>
      </div>

      <div class="sc-form-row">
        <div>
          <label>Mã sản phẩm (SKU) <span class="hint">không trùng trong shop, dùng khi đăng hàng loạt</span></label>
          <input v-model.trim="form.sku" maxlength="50" placeholder="VD: AOTHUN01" />
        </div>
        <div>
          <label>Danh mục của Shop <router-link :to="{ name: 'seller-categories' }" class="hint-link">Quản lý</router-link></label>
          <div v-if="shopCategories.length" class="shop-cats">
            <label v-for="c in shopCategories" :key="c.id" class="cat-chip" :class="{ on: form.shopCategoryIds.includes(c.id) }">
              <input v-model="form.shopCategoryIds" type="checkbox" :value="c.id" /> {{ c.name }}
            </label>
          </div>
          <p v-else class="hint no-cats">Shop chưa có danh mục. <router-link :to="{ name: 'seller-categories' }" class="hint-link">Tạo danh mục</router-link></p>
        </div>
      </div>

      <label>Ngành hàng</label>
      <select v-model="form.categoryId">
        <option :value="null">-- Chọn ngành hàng --</option>
        <optgroup v-for="c in categoryTree" :key="c.id" :label="c.name">
          <option :value="c.id">{{ c.name }} (chung)</option>
          <option v-for="sub in c.children" :key="sub.id" :value="sub.id">{{ sub.name }}</option>
        </optgroup>
      </select>
      <!-- computer vision: categories the cover photo looks like (MobileNetV2 + a classifier trained on Shoppi's photos) -->
      <div v-if="visionLoading || visionItems.length" class="vision">
        <span class="vision-label">📷 AI nhận diện từ ảnh bìa:</span>
        <span v-if="visionLoading" class="hint">đang xem ảnh...</span>
        <button v-for="v in visionItems" :key="v.categoryId" type="button" class="vision-chip"
          :class="{ on: form.categoryId === v.categoryId }" @click="form.categoryId = v.categoryId">
          {{ v.path }} <small>{{ Math.round(v.probability * 100) }}%</small>
        </button>
      </div>
    </section>

    <!-- AI: seller-side description generator. Seller fills quick facts,
         AI drafts a description, seller reviews/edits before saving -
         AI never publishes automatically. -->
    <section ref="aiEl" class="sc-card ai-box" :class="{ highlight: route.query.ai }">
      <div class="sc-card-head">
        <h2 class="sc-card-title ai-title">✨ Trợ Lý AI: Gợi Ý Mô Tả Sản Phẩm</h2>
        <span class="sc-card-sub">Điền vài thông tin nhanh, AI viết bản nháp mô tả (dùng cả ngành hàng và phân loại bạn đã nhập), bạn xem lại trước khi lưu</span>
      </div>
      <div class="sc-form-row three">
        <input v-model="aiForm.material" placeholder="Chất liệu (vd: cotton 100%)" />
        <input v-model="aiForm.usage" placeholder="Công dụng (vd: mặc hằng ngày)" />
        <input v-model="aiForm.targetUser" placeholder="Đối tượng (vd: nam, 20-35 tuổi)" />
      </div>
      <textarea v-model="aiForm.highlights" rows="2" maxlength="1000" placeholder="Điểm nổi bật, mỗi dòng một ý (vd: Không nhăn khi giặt máy)"></textarea>
      <div class="ai-actions">
        <label class="tone">Giọng văn
          <select v-model="aiForm.tone">
            <option value="friendly">Thân thiện, có emoji</option>
            <option value="professional">Chuyên nghiệp</option>
            <option value="short">Ngắn gọn</option>
          </select>
        </label>
        <button class="btn secondary" type="button" :disabled="aiLoading" @click="onGenerateDescription">
          {{ aiLoading ? 'Đang viết...' : form.description ? 'Viết lại mô tả' : 'Tạo Mô Tả Bằng AI' }}
        </button>
        <span v-if="aiSource" class="ai-source">{{ aiSource === 'ai' ? '✨ Viết bởi mô hình AI' : '✨ Bản nháp theo mẫu (chưa cấu hình mô hình AI)' }}</span>
      </div>
      <div v-if="titleSuggestion && titleSuggestion !== form.name" class="title-suggest">
        Gợi ý tên sản phẩm chuẩn tìm kiếm: <strong>{{ titleSuggestion }}</strong>
        <button type="button" class="link" @click="form.name = titleSuggestion.slice(0, 120)">Dùng tên này</button>
      </div>
    </section>

    <section class="sc-card">
      <div class="sc-card-head">
        <h2 class="sc-card-title">Mô tả sản phẩm</h2>
      </div>
      <div class="counter-wrap">
        <textarea v-model="form.description" rows="8" maxlength="4000" placeholder="Mô tả chi tiết: chất liệu, kích thước, hướng dẫn sử dụng, bảo hành..."></textarea>
        <span class="counter">{{ (form.description || '').length }}/4000</span>
      </div>
    </section>

    <!-- ===== technical specifications (filters of the shopping assistant, comparison table) ===== -->
    <section class="sc-card">
      <div class="sc-card-head">
        <h2 class="sc-card-title">📋 Thông số kỹ thuật <span class="hint">trợ lý AI dùng để lọc ("RAM 16GB", "pin 5000mAh") và so sánh</span></h2>
        <button type="button" class="btn ghost small seo-btn" :disabled="specLoading || !form.name.trim()" @click="fillSpecs">
          {{ specLoading ? 'Đang đọc...' : '🤖 AI điền thông số' }}
        </button>
      </div>
      <p v-if="specNote" class="hint block-hint">{{ specNote }}</p>
      <div class="spec-grid">
        <label v-for="f in specFields" :key="f.key" class="spec-field">
          <span>{{ f.label }}</span>
          <span class="spec-input">
            <input v-model.trim="form.specs[f.key]" :type="f.numeric ? 'number' : 'text'" :step="f.numeric ? 'any' : undefined" min="0"
              :placeholder="f.numeric ? 'Số' : ''" maxlength="120" />
            <em v-if="f.unit">{{ f.unit }}</em>
          </span>
        </label>
      </div>
    </section>

    <!-- ===== SEO keywords from real searches ===== -->
    <section class="sc-card">
      <div class="sc-card-head">
        <h2 class="sc-card-title">🔎 Từ khóa SEO <span class="hint">từ lượt tìm kiếm thật của người mua</span></h2>
        <button type="button" class="btn ghost small seo-btn" :disabled="seoLoading || !form.name.trim()" @click="loadSeo">
          {{ seoLoading ? 'Đang phân tích...' : seo ? 'Phân tích lại' : 'Gợi ý từ khóa' }}
        </button>
      </div>
      <p v-if="!seo" class="hint block-hint">Nhập tên (và ngành hàng) rồi bấm "Gợi ý từ khóa": Shoppi tìm các cụm người mua hay gõ trong 90 ngày qua và kiểm tra tên/mô tả của bạn đã có chưa.</p>
      <template v-else>
        <div v-if="!seo.keywords.length" class="hint block-hint">Chưa có đủ dữ liệu tìm kiếm cho sản phẩm này.</div>
        <div class="seo-list">
          <span v-for="k in seo.keywords" :key="k.keyword" class="seo-kw" :class="[k.group, { ok: k.inName }]"
                :title="k.group === 'related' ? 'Từ khóa liên quan trong cùng ngành hàng' : k.inName ? 'Đã có trong tên sản phẩm' : 'Chưa có trong tên'">
            {{ k.inName ? '✓ ' : '' }}{{ k.keyword }}
            <small>{{ k.searches != null ? `${k.searches} lượt` : 'AI gợi ý' }}</small>
          </span>
        </div>
        <p class="hint block-hint">✓ đã có trong tên · viền cam: mô tả đúng sản phẩm · viền xám: liên quan trong ngành hàng (chỉ tham khảo)</p>
        <ul v-if="seo.tips.length" class="seo-tips">
          <li v-for="t in seo.tips" :key="t">{{ t }}</li>
        </ul>
      </template>
    </section>

    <!-- ===== sales info ===== -->
    <section class="sc-card">
      <div class="sc-card-head">
        <h2 class="sc-card-title">Thông tin bán hàng</h2>
      </div>

      <div class="sc-form-row">
        <div>
          <label>Giá bán (₫) <span class="req">*</span></label>
          <input v-model.number="form.price" type="number" min="1" placeholder="Nhập giá" />
        </div>
        <div>
          <label>Giá gốc (₫) <span class="hint">hiển thị gạch ngang, phải lớn hơn giá bán</span></label>
          <input v-model.number="form.originalPrice" type="number" min="1" placeholder="Không bắt buộc" />
        </div>
      </div>
      <PriceSuggestion :name="form.name" :category-id="form.categoryId" :current-price="Number(form.price) || null" @apply="(p) => (form.price = p)" />

      <label>Phân loại hàng</label>
      <VariantEditor v-model="variantModel" :base-price="Number(form.price) || 0" :product-sku="form.sku" />

      <div v-if="!variantModel.rows.length" class="stock-field">
        <label>Kho hàng <span class="req">*</span></label>
        <input v-model.number="form.stock" type="number" min="0" placeholder="0" />
      </div>
      <p v-else class="hint block-hint">Kho của sản phẩm = tổng kho các phân loại.</p>
    </section>

    <!-- ===== flash sale ===== -->
    <section class="sc-card">
      <div class="sc-card-head">
        <h2 class="sc-card-title">⚡ Flash Sale</h2>
        <label class="switch-label">
          <input v-model="flashOn" type="checkbox" />
          Bật Flash Sale cho sản phẩm này
        </label>
      </div>
      <div v-if="flashOn" class="sc-form-row three">
        <div>
          <label>Giá Flash Sale (₫) <span class="req">*</span></label>
          <input v-model.number="form.flashSalePrice" type="number" min="1" placeholder="Thấp hơn giá bán" />
        </div>
        <div>
          <label>Bắt đầu <span class="req">*</span></label>
          <input v-model="form.flashSaleStart" type="datetime-local" />
        </div>
        <div>
          <label>Kết thúc <span class="req">*</span></label>
          <input v-model="form.flashSaleEnd" type="datetime-local" />
        </div>
      </div>
      <div v-if="flashOn" class="sc-form-row">
        <div>
          <label>Số suất Flash Sale <span class="hint">trống = bán giá sốc đến hết kho</span></label>
          <input v-model.number="form.flashSaleStock" type="number" min="1" placeholder="VD: 50" />
        </div>
        <div>
          <label>Tối đa mỗi khách <span class="hint">trống = không giới hạn</span></label>
          <input v-model.number="form.flashSaleMaxPerBuyer" type="number" min="1" placeholder="VD: 2" />
        </div>
      </div>
      <p v-if="flashOn && form.flashSaleSold" class="hint">Đã bán {{ form.flashSaleSold }} suất trong đợt này. <router-link :to="{ name: 'seller-flash-sale' }">Quản lý Flash Sale</router-link></p>
      <p v-else class="hint">Sản phẩm đang Flash Sale được hiển thị ở mục FLASH SALE trên trang chủ kèm đồng hồ đếm ngược.</p>
    </section>

    <!-- ===== wholesale tiers ("Mua nhiều giảm giá") ===== -->
    <section class="sc-card">
      <div class="sc-card-head">
        <h2 class="sc-card-title">Mua nhiều giảm giá <span class="hint">(giá sỉ, tối đa 5 khoảng)</span></h2>
      </div>
      <p class="hint block-hint">Khi người mua đặt từ số lượng tối thiểu trở lên trong một đơn (gộp mọi phân loại), giá gốc được thay bằng đơn giá bên dưới. Không áp dụng khi đang Flash Sale.</p>
      <div v-for="(t, i) in form.wholesaleTiers" :key="i" class="tier-row">
        <span class="tier-label">Khoảng {{ i + 1 }}</span>
        <label class="tier-field">Từ <input v-model.number="t.minQty" type="number" min="2" placeholder="SL" /> sản phẩm</label>
        <label class="tier-field">Đơn giá ₫ <input v-model.number="t.price" type="number" min="1" placeholder="Giá" /></label>
        <button type="button" class="link-btn" @click="form.wholesaleTiers.splice(i, 1)">Xóa</button>
      </div>
      <button v-if="form.wholesaleTiers.length < 5" type="button" class="btn ghost small mt-s" @click="addTier">+ Thêm khoảng giá</button>
    </section>

    <!-- ===== shipping & returns ===== -->
    <section class="sc-card">
      <div class="sc-card-head">
        <h2 class="sc-card-title">Vận chuyển & Đổi trả</h2>
      </div>
      <label class="switch-label">
        <input v-model="form.freeShipping" type="checkbox" />
        Miễn phí vận chuyển (Freeship) — shop chịu phí ship ₫20.000/đơn
      </label>
      <label class="switch-label mt">
        <input v-model="form.preOrder" type="checkbox" />
        Hàng đặt trước (Pre-order) — cần thêm thời gian chuẩn bị hàng
      </label>
      <div v-if="form.preOrder" class="preorder-days">
        Thời gian chuẩn bị:
        <input v-model.number="form.preOrderDays" type="number" min="7" max="30" /> ngày <span class="hint">(7–30 ngày)</span>
      </div>
      <label class="mt">Chính sách đổi trả</label>
      <select v-model.number="form.returnDays" class="narrow">
        <option :value="0">Không hỗ trợ đổi trả</option>
        <option v-for="d in [3, 7, 15, 30]" :key="d" :value="d">Đổi trả trong {{ d }} ngày</option>
      </select>
      <p class="policy-hint">Mặc định theo <router-link :to="{ name: 'seller-policies' }">Chính sách Shop</router-link></p>
    </section>

    <div class="sticky-actions">
      <p v-if="error" class="form-error">{{ error }}</p>
      <router-link :to="{ name: 'seller-products' }" class="btn ghost">Hủy</router-link>
      <button class="btn" type="submit" :disabled="saving">{{ saving ? 'Đang lưu...' : isEdit ? 'Lưu thay đổi' : 'Lưu & Hiển thị' }}</button>
    </div>
  </form>
</template>

<script setup>
import { ref, computed, onMounted, nextTick, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import MediaUploader from '../../components/MediaUploader.vue'
import { createProduct, updateProduct, myProduct, categoryTree as fetchCategoryTree, myShopCategories } from '../../api/products'
import VariantEditor from '../../components/product/VariantEditor.vue'
import { emptyVariantModel, toVariantModel, fromVariantModel, validateVariantModel } from '../../utils/variants'
import { categoryFromImage, generateDescription, seoKeywords, extractSpecs } from '../../api/ai'
import { specTemplate } from '../../api/products'
import PriceSuggestion from '../../components/product/PriceSuggestion.vue'
import { getMyShop } from '../../api/shop'
import { extractError } from '../../utils/apiError'
import { toLocalInput } from '../../utils/format'

const route = useRoute()
const router = useRouter()
const isEdit = computed(() => !!route.params.id)

const categoryTree = ref([])
const ready = ref(false)
const loadError = ref('')
const aiLoading = ref(false)
const saving = ref(false)
const error = ref('')
const aiEl = ref(null)
const flashOn = ref(false)

const aiForm = ref({ material: '', usage: '', targetUser: '', highlights: '', tone: 'friendly' })
const aiSource = ref('')
const moderation = ref(null) // edit mode: moderation state of the product
const titleSuggestion = ref('')
const form = ref({
  name: '', sku: '', description: '', price: null, originalPrice: null, stock: 0, categoryId: null, shopCategoryIds: [],
  imageUrls: [], videoUrl: null, freeShipping: false, returnDays: 7,
  wholesaleTiers: [], preOrder: false, preOrderDays: 7, specs: {},
  flashSalePrice: null, flashSaleStart: '', flashSaleEnd: '', flashSaleStock: null, flashSaleMaxPerBuyer: null
})
const variantModel = ref(emptyVariantModel())
const shopCategories = ref([])

// "Goi y danh muc tu anh": asked again whenever the cover photo changes; the seller clicks a suggestion to use it
const visionItems = ref([])
const visionLoading = ref(false)
let visionFor = ''
watch(() => form.value.imageUrls[0], async (url) => {
  if (!url || url === visionFor || /\.(mp4|webm)$/i.test(url)) {
    if (!url) visionItems.value = []
    return
  }
  visionFor = url
  visionLoading.value = true
  try {
    const { data } = await categoryFromImage(url)
    if (visionFor === url) visionItems.value = data.items || []
  } catch {
    visionItems.value = []
  } finally {
    visionLoading.value = false
  }
})

// MediaUploader works with a list; the product has at most one video
const videoList = computed({
  get: () => (form.value.videoUrl ? [form.value.videoUrl] : []),
  set: (list) => { form.value.videoUrl = list[0] || null }
})


async function onGenerateDescription() {
  if (!form.value.name.trim()) {
    error.value = 'Vui lòng nhập tên sản phẩm trước khi dùng AI'
    return
  }
  error.value = ''
  aiLoading.value = true
  try {
    // variant groups as "Màu sắc: Đỏ, Xanh" so the draft lists them
    const variants = variantModel.value.tiers.filter(t => t.name && t.options.length)
      .map(t => `${t.name}: ${t.options.map(o => o.value).filter(Boolean).join(', ')}`)
    const { data } = await generateDescription({ productName: form.value.name, categoryId: form.value.categoryId, variants, ...aiForm.value })
    form.value.description = data.reply
    aiSource.value = data.source
    titleSuggestion.value = data.titleSuggestion || ''
  } catch (e) {
    error.value = extractError(e)
  } finally {
    aiLoading.value = false
  }
}

function validate() {
  const f = form.value
  if (!f.imageUrls.length) return 'Vui lòng thêm ít nhất 1 hình ảnh sản phẩm'
  if (!f.name.trim()) return 'Vui lòng nhập tên sản phẩm'
  if (!(f.price > 0)) return 'Vui lòng nhập giá bán lớn hơn 0'
  if (f.originalPrice && f.originalPrice <= f.price) return 'Giá gốc phải lớn hơn giá bán'
  if (f.sku && !/^[A-Za-z0-9._-]+$/.test(f.sku)) return 'SKU chỉ gồm chữ, số và . _ -'
  const variantError = validateVariantModel(variantModel.value)
  if (variantError) return variantError
  if (!variantModel.value.rows.length && !(f.stock >= 0)) return 'Vui lòng nhập kho hàng'
  if (flashOn.value) {
    if (!(f.flashSalePrice > 0) || !f.flashSaleStart || !f.flashSaleEnd) return 'Vui lòng nhập đủ giá và thời gian Flash Sale'
    if (f.flashSalePrice >= f.price) return 'Giá Flash Sale phải thấp hơn giá bán'
    if (new Date(f.flashSaleEnd) <= new Date(f.flashSaleStart)) return 'Thời gian kết thúc phải sau thời gian bắt đầu'
  }
  let prevQty = 1, prevPrice = f.price
  for (const t of f.wholesaleTiers.filter(t => t.minQty || t.price)) {
    if (!(t.minQty >= 2) || !(t.price > 0)) return 'Mỗi khoảng giá sỉ cần số lượng (từ 2) và đơn giá'
    if (t.minQty <= prevQty) return 'Số lượng các khoảng giá sỉ phải tăng dần'
    if (t.price >= prevPrice) return 'Đơn giá sỉ phải thấp hơn giá bán và giảm dần theo số lượng'
    if (t.price < f.price * 0.5) return 'Đơn giá sỉ không được thấp hơn 50% giá bán'
    prevQty = t.minQty; prevPrice = t.price
  }
  if (f.preOrder && !(f.preOrderDays >= 7 && f.preOrderDays <= 30)) return 'Hàng đặt trước cần thời gian chuẩn bị từ 7 đến 30 ngày'
  return ''
}

// ----- "Thông số kỹ thuật": the category's fields, plus any other spec the product already has -----
const template = ref([])
const specLoading = ref(false)
const specNote = ref('')
const SPEC_LABELS = { brand: 'Thương hiệu', chip: 'Chip / CPU', ram_gb: 'RAM', storage_gb: 'Bộ nhớ trong', screen_inch: 'Màn hình', battery_mah: 'Dung lượng pin',
  battery_hours: 'Thời lượng pin', camera_mp: 'Camera chính', os: 'Hệ điều hành', connection: 'Kết nối', anc: 'Chống ồn chủ động', water_resistance: 'Kháng nước',
  power_w: 'Công suất', material: 'Chất liệu', volume_ml: 'Dung tích', weight: 'Trọng lượng', size: 'Kích thước', origin: 'Xuất xứ', warranty: 'Bảo hành',
  gpu: 'Card đồ họa', resolution: 'Độ phân giải', fit: 'Kiểu dáng', net_weight: 'Khối lượng tịnh', skin_type: 'Loại da phù hợp', author: 'Tác giả',
  publisher: 'Nhà xuất bản', pages: 'Số trang', age: 'Độ tuổi phù hợp', expiry: 'Hạn sử dụng' }
const SPEC_UNITS = { ram_gb: 'GB', storage_gb: 'GB', screen_inch: 'inch', battery_mah: 'mAh', battery_hours: 'giờ', camera_mp: 'MP', power_w: 'W', volume_ml: 'ml', pages: 'trang' }
const specFields = computed(() => {
  const keys = new Set(template.value.map(f => f.key))
  const extra = Object.keys(form.value.specs || {}).filter(k => !keys.has(k) && form.value.specs[k] !== '' && form.value.specs[k] != null)
    .map(k => ({ key: k, label: SPEC_LABELS[k] || k, unit: SPEC_UNITS[k], numeric: !!SPEC_UNITS[k] }))
  return [...template.value, ...extra]
})
watch(() => form.value.categoryId, async (id) => {
  try { template.value = (await specTemplate(id)).data } catch { template.value = [] }
}, { immediate: true })
async function fillSpecs() {
  specLoading.value = true
  specNote.value = ''
  try {
    const { data } = await extractSpecs({ name: form.value.name, description: form.value.description, categoryId: form.value.categoryId })
    let added = 0
    for (const [k, v] of Object.entries(data.specs)) {
      if (form.value.specs[k] === undefined || form.value.specs[k] === '' || form.value.specs[k] === null) { form.value.specs[k] = v; added++ }
    }
    specNote.value = added
      ? `Đã điền ${added} thông số ${data.source === 'ai' ? 'bằng AI' : data.source === 'model' ? 'bằng mô hình Shoppi tự huấn luyện' : 'từ tên và mô tả'}. Hãy kiểm tra lại trước khi lưu.`
      : 'Không tìm thấy thêm thông số trong tên/mô tả. Bạn có thể ghi thông số vào mô tả (VD: "RAM 8GB, pin 5000mAh") rồi thử lại.'
  } catch (e) {
    specNote.value = extractError(e)
  } finally {
    specLoading.value = false
  }
}

const seo = ref(null)
const seoLoading = ref(false)
async function loadSeo() {
  seoLoading.value = true
  try {
    seo.value = (await seoKeywords({ name: form.value.name, categoryId: form.value.categoryId, description: form.value.description })).data
  } catch (e) {
    error.value = extractError(e)
  } finally {
    seoLoading.value = false
  }
}

function addTier() {
  const tiers = form.value.wholesaleTiers
  const last = tiers[tiers.length - 1]
  const base = last?.price || form.value.price || 0
  tiers.push({ minQty: last?.minQty ? last.minQty + 5 : 5, price: base ? Math.round(base * 0.95 / 100) * 100 : null })
}

async function onSubmit() {
  error.value = validate()
  if (error.value) return
  const f = form.value
  const payload = {
    ...f,
    name: f.name.trim(),
    originalPrice: f.originalPrice || null,
    flashSalePrice: flashOn.value ? f.flashSalePrice : null,
    flashSaleStart: flashOn.value ? f.flashSaleStart : null,
    flashSaleEnd: flashOn.value ? f.flashSaleEnd : null,
    flashSaleStock: flashOn.value ? f.flashSaleStock || null : null,
    flashSaleMaxPerBuyer: flashOn.value ? f.flashSaleMaxPerBuyer || null : null,
    sku: f.sku || null,
    wholesaleTiers: f.wholesaleTiers.filter(t => t.minQty && t.price),
    preOrderDays: f.preOrder ? f.preOrderDays : null,
    specs: Object.fromEntries(Object.entries(f.specs || {}).filter(([, v]) => v !== '' && v != null).map(([k, v]) => [k, String(v)])),
    ...fromVariantModel(variantModel.value)
  }
  saving.value = true
  try {
    if (isEdit.value) await updateProduct(route.params.id, payload)
    else await createProduct(payload)
    router.push({ name: 'seller-products' })
  } catch (e) {
    error.value = extractError(e)
  } finally {
    saving.value = false
  }
}

// a new product starts with the shop's return policy (Chinh sach shop)
async function useShopDefaults() {
  try {
    const { data: shop } = await getMyShop()
    if (shop.defaultReturnDays != null) form.value.returnDays = shop.defaultReturnDays
  } catch {
    // keep the built-in default
  }
}

onMounted(async () => {
  try {
    const [{ data: tree }, { data: cats }] = await Promise.all([
      fetchCategoryTree(),
      myShopCategories(),
      isEdit.value ? loadProduct() : useShopDefaults()
    ])
    categoryTree.value = tree
    shopCategories.value = cats
  } catch (e) {
    loadError.value = extractError(e)
    return
  }
  ready.value = true

  // "Cong cu AI viet mo ta" in the sidebar lands here with ?ai=1
  if (route.query.ai) {
    await nextTick()
    aiEl.value?.scrollIntoView({ behavior: 'smooth', block: 'center' })
  }
})

async function loadProduct() {
  const { data: p } = await myProduct(route.params.id)
  moderation.value = p
  form.value = {
    name: p.name,
    sku: p.sku || '',
    shopCategoryIds: [...(p.shopCategoryIds || [])],
    description: p.description || '',
    price: Number(p.basePrice),
    originalPrice: p.listPrice ? Number(p.listPrice) : null,
    stock: p.stock,
    categoryId: p.categoryId,
    imageUrls: [...p.imageUrls],
    videoUrl: p.videoUrl,
    freeShipping: p.freeShipping,
    returnDays: p.returnDays,
    wholesaleTiers: (p.wholesaleTiers || []).map(t => ({ minQty: t.minQty, price: Number(t.price) })),
    preOrder: !!p.preOrder,
    preOrderDays: p.preOrderDays || 7,
    specs: { ...(p.specs || {}) },
    flashSalePrice: p.flashSalePrice ? Number(p.flashSalePrice) : null,
    flashSaleStart: toLocalInput(p.flashSaleStart),
    flashSaleEnd: toLocalInput(p.flashSaleEnd),
    flashSaleStock: p.flashSaleStock,
    flashSaleMaxPerBuyer: p.flashSaleMaxPerBuyer,
    flashSaleSold: p.flashSaleSold
  }
  variantModel.value = toVariantModel(p)
  flashOn.value = !!p.flashSalePrice
}
</script>

<style scoped>
.hint { font-size: 12px; color: var(--color-text-faint); font-weight: 400; }
.block-hint { margin: 0; }
.mt { margin-top: 18px; }
.counter-wrap { position: relative; }
.counter-wrap input { padding-right: 70px; }
.counter { position: absolute; right: 10px; top: 10px; font-size: 12px; color: var(--color-text-faint); }
.counter-wrap textarea + .counter { top: auto; bottom: 22px; }

.ai-box { background: linear-gradient(135deg, #fff8f6, #fff); border: 1px dashed var(--color-primary); }
.ai-box.highlight { box-shadow: 0 0 0 3px var(--color-primary-light); }
.ai-title { color: var(--color-primary); }
.ai-box textarea { margin: 0 0 10px; }
.ai-actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.tone { display: flex; align-items: center; gap: 8px; font-size: 13px; color: var(--color-text-muted); margin: 0; }
.tone select { margin: 0; width: auto; padding: 6px 8px; }
.ai-source { font-size: 12px; color: #6941c6; }
.title-suggest { margin-top: 10px; font-size: 13px; background: white; border: 1px solid var(--color-border); border-radius: 4px; padding: 8px 10px; }
.title-suggest .link { background: none; border: none; color: #2673dd; cursor: pointer; font-size: 13px; }
.sc-form-row.three { grid-template-columns: repeat(3, 1fr); gap: 12px; }

.hint-link { font-size: 12px; color: #2673dd; margin-left: 6px; font-weight: 400; }
.shop-cats { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 12px; }
.cat-chip { display: inline-flex !important; align-items: center; gap: 4px; border: 1px solid #ddd; border-radius: 999px; padding: 5px 12px; font-size: 13px; cursor: pointer; color: var(--color-text) !important; margin: 0 !important; }
.cat-chip.on { border-color: var(--color-primary); color: var(--color-primary) !important; background: var(--color-primary-light); }
.cat-chip input { display: none; }
.no-cats { margin: 10px 0 12px; }
.stock-field { max-width: 50%; }

.switch-label { display: flex; align-items: center; gap: 8px; cursor: pointer; color: var(--color-text) !important; font-size: 14px; margin: 0; }
.switch-label input { width: auto; margin: 0; accent-color: var(--color-primary); }
.sc-card-head .switch-label { margin-left: auto; }
.narrow { max-width: 320px; }

.sticky-actions {
  position: sticky; bottom: 0; z-index: 5;
  display: flex; align-items: center; justify-content: flex-end; gap: 12px;
  background: var(--color-surface);
  padding: 14px 24px;
  box-shadow: 0 -2px 8px rgba(0, 0, 0, 0.06);
  border-radius: 4px;
}
.form-error { color: #d33; font-size: 13px; margin: 0 auto 0 0; }

@media (max-width: 640px) {
  .sc-form-row.three { grid-template-columns: 1fr; }
  .stock-field { max-width: none; }
}
.tier-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin-top: 10px; }
.tier-label { font-size: 13px; color: var(--color-text-muted); min-width: 64px; }
.tier-field { display: flex !important; align-items: center; gap: 6px; margin: 0 !important; font-size: 13px; font-weight: 400; }
.tier-field input { width: 110px; margin: 0; }
.link-btn { background: none; border: none; color: #d33; cursor: pointer; font-size: 13px; }
.mt-s { margin-top: 12px; }
.preorder-days { display: flex; align-items: center; gap: 8px; margin-top: 10px; font-size: 14px; }
.preorder-days input { width: 80px; margin: 0; }
.seo-btn { margin-left: auto; }
.spec-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(240px, 1fr)); gap: 10px 16px; }
.spec-field { display: flex; flex-direction: column; gap: 4px; font-size: 13px; color: var(--color-text-muted); }
.spec-input { display: flex; align-items: center; gap: 6px; }
.spec-input input { flex: 1; min-width: 0; }
.spec-input em { font-style: normal; color: var(--color-text-faint); font-size: 12px; }
.seo-list { display: flex; flex-wrap: wrap; gap: 8px; margin: 4px 0 8px; }
.seo-kw { border: 1px solid var(--color-primary); border-radius: 14px; padding: 3px 12px; font-size: 13px; background: white; }
.seo-kw small { color: var(--color-text-faint); margin-left: 4px; }
.seo-kw.related { border-color: var(--color-border); color: var(--color-text-muted); }
.seo-kw.ok { background: #e8f6ee; border-color: #0a7d3b; color: #0a7d3b; }
.seo-tips { margin: 8px 0 0; padding-left: 18px; font-size: 13px; line-height: 1.8; color: #8a5a00; }
.policy-hint { font-size: 12px; color: var(--color-text-faint); margin: 6px 0 0; }
.policy-hint a { color: #2673dd; }
.mod-banner { border-radius: 6px; padding: 10px 14px; margin-bottom: 16px; font-size: 14px; line-height: 1.6; }
.mod-banner.PENDING { background: #fff8e6; color: #8a5a00; border: 1px solid #ffe2a8; }
.mod-banner.REJECTED, .mod-banner.REMOVED { background: #fdecea; color: #b42318; border: 1px solid #f5c2bd; }
.mod-hint { font-size: 13px; }
.vision { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; margin-top: 8px; font-size: 13px; }
.vision-label { color: var(--color-text-muted); }
.vision-chip { border: 1px solid var(--color-border); background: #fff; border-radius: 14px; padding: 3px 10px; cursor: pointer; font-size: 13px; }
.vision-chip small { color: var(--color-text-faint); margin-left: 2px; }
.vision-chip:hover { border-color: var(--color-primary); }
.vision-chip.on { border-color: var(--color-primary); color: var(--color-primary); background: #fff4f1; }
</style>
