<template>
  <!-- styled with Tailwind utilities (tw- prefix) on top of the shared sc-card blocks -->
  <div>
    <!-- ===== VNPay ===== -->
    <section class="sc-card">
      <div class="sc-card-head tw-items-center">
        <h2 class="sc-card-title">Cổng Thanh Toán VNPay</h2>
        <span class="tw-text-[13px] tw-font-semibold" :class="vn?.ready ? 'tw-text-green-600' : 'tw-text-amber-700'">
          {{ !vn ? '' : vn.ready ? (vn.sandbox ? '● Đang hoạt động (sandbox)' : '● Đang hoạt động') : vn.enabled ? '● Chưa đủ thông tin kết nối' : '● Đang tắt' }}
        </span>
      </div>
      <div v-if="!vn" class="sc-empty">Đang tải...</div>
      <template v-else>
        <div class="tw-grid tw-grid-cols-1 tw-gap-3 md:tw-grid-cols-3">
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">Mã website (vnp_TmnCode)<input v-model.trim="v.tmnCode" autocomplete="off" placeholder="VD: 2QXUI4J4" /></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">Chuỗi bí mật (vnp_HashSecret)<input v-model="v.hashSecret" type="password" autocomplete="new-password"
                 :placeholder="vn.secretSet ? '•••••••• (đã lưu, nhập để thay)' : 'Hash secret'" /></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500"><span>Trạng thái</span><span class="tw-flex tw-h-9 tw-items-center tw-gap-1.5 tw-text-neutral-800"><input v-model="v.enabled" type="checkbox" class="!tw-w-auto" /> Cho phép thanh toán qua VNPay</span></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500 md:tw-col-span-3">URL thanh toán<input v-model.trim="v.payUrl" placeholder="https://sandbox.vnpayment.vn/paymentv2/vpcpay.html" /></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500 md:tw-col-span-3">URL API (truy vấn / hoàn tiền)<input v-model.trim="v.apiUrl" placeholder="https://sandbox.vnpayment.vn/merchant_webapi/api/transaction" /></label>
        </div>
        <dl class="tw-my-3.5 tw-grid tw-grid-cols-1 tw-gap-x-3 tw-gap-y-1.5 tw-text-[13px] md:tw-grid-cols-[130px_1fr]">
          <dt class="tw-text-neutral-500">Return URL</dt><dd class="tw-m-0 tw-break-all"><code class="tw-rounded tw-bg-neutral-100 tw-px-1.5 tw-py-px tw-text-xs">{{ vn.returnUrl }}</code></dd>
          <dt class="tw-text-neutral-500">IPN URL</dt><dd class="tw-m-0 tw-break-all"><code class="tw-rounded tw-bg-neutral-100 tw-px-1.5 tw-py-px tw-text-xs">{{ vn.ipnUrl }}</code> — khai báo trong trang quản trị merchant VNPay (cần địa chỉ công khai)</dd>
          <dt class="tw-text-neutral-500">Nguồn cấu hình</dt><dd class="tw-m-0 tw-break-all">{{ SOURCE[vn.source] }}</dd>
        </dl>
        <p class="tw-text-xs tw-text-neutral-400">Đăng ký tài khoản sandbox tại sandbox.vnpayment.vn để nhận TMN code và hash secret. Hash secret được mã hóa khi lưu.</p>
        <div class="tw-flex tw-flex-wrap tw-items-center tw-justify-end tw-gap-2.5">
          <span v-if="vMsg" :class="vOk ? 'tw-text-green-600' : 'tw-text-red-600'" class="tw-text-[13px]">{{ vMsg }}</span>
          <button type="button" class="btn sm" :disabled="busy" @click="saveVn">Lưu cấu hình VNPay</button>
        </div>
      </template>
    </section>

    <!-- ===== MoMo / ZaloPay ===== -->
    <section v-for="wg in WALLET_GATEWAYS" :key="wg.id" class="sc-card">
      <div class="sc-card-head tw-items-center">
        <h2 class="sc-card-title">Cổng Thanh Toán {{ wg.name }}</h2>
        <span class="tw-text-[13px] tw-font-semibold" :class="wc[wg.id]?.ready ? 'tw-text-green-600' : 'tw-text-amber-700'">
          {{ !wc[wg.id] ? '' : wc[wg.id].ready ? (wc[wg.id].sandbox ? '● Đang hoạt động (sandbox)' : '● Đang hoạt động') : wc[wg.id].enabled ? '● Chưa đủ thông tin: dùng ví mô phỏng' : '● Đang tắt: dùng ví mô phỏng' }}
        </span>
      </div>
      <div v-if="!wc[wg.id]" class="sc-empty">Đang tải...</div>
      <template v-else>
        <div class="tw-grid tw-grid-cols-1 tw-gap-3 md:tw-grid-cols-3">
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">{{ wg.idLabel }}<input v-model.trim="wf[wg.id].id" autocomplete="off" :placeholder="wg.idHint" /></label>
          <label v-if="wg.id === 'momo'" class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">Access key<input v-model.trim="wf[wg.id].access" autocomplete="off" /></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">{{ wg.secretLabel }}<input v-model="wf[wg.id].secret" type="password" autocomplete="new-password"
                 :placeholder="wc[wg.id].secretSet ? '•••••••• (đã lưu, nhập để thay)' : wg.secretLabel" /></label>
          <label v-if="wg.id === 'zalopay'" class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">Key2 (kiểm tra callback)<input v-model="wf[wg.id].key2" type="password" autocomplete="new-password"
                 :placeholder="wc[wg.id].key2Set ? '•••••••• (đã lưu, nhập để thay)' : 'Key2'" /></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500"><span>Trạng thái</span><span class="tw-flex tw-h-9 tw-items-center tw-gap-1.5 tw-text-neutral-800"><input v-model="wf[wg.id].enabled" type="checkbox" class="!tw-w-auto" /> Dùng cổng {{ wg.name }} thật</span></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500 md:tw-col-span-3">Địa chỉ cổng<input v-model.trim="wf[wg.id].endpoint" :placeholder="wg.endpoint" /></label>
        </div>
        <dl class="tw-my-3.5 tw-grid tw-grid-cols-1 tw-gap-x-3 tw-gap-y-1.5 tw-text-[13px] md:tw-grid-cols-[130px_1fr]">
          <dt class="tw-text-neutral-500">Trang trả về</dt><dd class="tw-m-0 tw-break-all"><code class="tw-rounded tw-bg-neutral-100 tw-px-1.5 tw-py-px tw-text-xs">{{ wc[wg.id].returnUrl }}</code></dd>
          <dt class="tw-text-neutral-500">{{ wg.id === 'momo' ? 'IPN URL' : 'Callback URL' }}</dt><dd class="tw-m-0 tw-break-all"><code class="tw-rounded tw-bg-neutral-100 tw-px-1.5 tw-py-px tw-text-xs">{{ wc[wg.id].ipnUrl }}</code> — gửi tự động khi tạo giao dịch (cần địa chỉ công khai; chạy trên máy thì hệ thống tự hỏi lại cổng khi người mua quay về)</dd>
          <dt class="tw-text-neutral-500">Nguồn cấu hình</dt><dd class="tw-m-0 tw-break-all">{{ SOURCE[wc[wg.id].source] }}</dd>
        </dl>
        <p class="tw-text-xs tw-text-neutral-400">{{ wg.help }} Khóa bí mật được mã hóa khi lưu. Chưa cấu hình thì ví {{ wg.name }} dùng trang thanh toán mô phỏng.</p>
        <div class="tw-flex tw-flex-wrap tw-items-center tw-justify-end tw-gap-2.5">
          <span v-if="wMsg[wg.id]" :class="wOk[wg.id] ? 'tw-text-green-600' : 'tw-text-red-600'" class="tw-text-[13px]">{{ wMsg[wg.id] }}</span>
          <button type="button" class="btn sm ghost" :disabled="busy || !wc[wg.id].ready" @click="testWallet(wg)">Kiểm tra kết nối</button>
          <button type="button" class="btn sm" :disabled="busy" @click="saveWallet(wg)">Lưu cấu hình {{ wg.name }}</button>
        </div>
      </template>
    </section>

    <!-- ===== GHN ===== -->
    <section class="sc-card">
      <div class="sc-card-head tw-items-center">
        <h2 class="sc-card-title">Đơn Vị Vận Chuyển Giao Hàng Nhanh (GHN)</h2>
        <span class="tw-text-[13px] tw-font-semibold" :class="gh?.ready ? 'tw-text-green-600' : 'tw-text-amber-700'">
          {{ !gh ? '' : gh.ready ? (gh.sandbox ? '● Đã kết nối (sandbox)' : '● Đã kết nối') : gh.enabled ? '● Chưa kết nối: dùng vận chuyển mô phỏng' : '● Đang tắt: dùng vận chuyển mô phỏng' }}
        </span>
      </div>
      <div v-if="!gh" class="sc-empty">Đang tải...</div>
      <template v-else>
        <div class="tw-grid tw-grid-cols-1 tw-gap-3 md:tw-grid-cols-3">
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">Token API<input v-model="g.token" type="password" autocomplete="new-password"
                 :placeholder="gh.tokenSet ? '•••••••• (đã lưu, nhập để thay)' : 'Token GHN'" /></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">Mã cửa hàng (ShopId)<input v-model.trim="g.shopId" inputmode="numeric" placeholder="VD: 885" /></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500"><span>Trạng thái</span><span class="tw-flex tw-h-9 tw-items-center tw-gap-1.5 tw-text-neutral-800"><input v-model="g.enabled" type="checkbox" class="!tw-w-auto" /> Dùng GHN thật cho đơn GHN</span></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500 md:tw-col-span-3">URL API<input v-model.trim="g.apiUrl" placeholder="https://dev-online-gateway.ghn.vn/shiip/public-api" /></label>
        </div>
        <dl class="tw-my-3.5 tw-grid tw-grid-cols-1 tw-gap-x-3 tw-gap-y-1.5 tw-text-[13px] md:tw-grid-cols-[130px_1fr]">
          <dt class="tw-text-neutral-500">Webhook</dt><dd class="tw-m-0 tw-break-all"><code class="tw-rounded tw-bg-neutral-100 tw-px-1.5 tw-py-px tw-text-xs">&lt;địa chỉ backend công khai&gt;{{ gh.webhookPath }}</code> — khai báo trong trang khách hàng GHN để nhận trạng thái đơn</dd>
          <dt class="tw-text-neutral-500">Nguồn cấu hình</dt><dd class="tw-m-0 tw-break-all">{{ SOURCE[gh.source] }}</dd>
        </dl>
        <ul class="tw-mb-3 tw-mt-1.5 tw-pl-[18px] tw-text-xs tw-leading-relaxed tw-text-neutral-400">
          <li>Khi đã kết nối: phí ship GHN ở bước thanh toán lấy từ API GHN; đơn GHN được tạo vận đơn thật khi người bán bấm "Chuẩn bị hàng" (mã vận đơn = mã GHN); trạng thái giao hàng cập nhật qua webhook.</li>
          <li>Shop cần khai báo đủ phường/xã và quận/huyện lấy hàng trong Hồ sơ shop. Nếu GHN không báo giá được, hệ thống dùng bảng phí mô phỏng.</li>
          <li>Đăng ký tài khoản thử nghiệm tại 5sao.ghn.dev để lấy token và ShopId. Token được mã hóa khi lưu.</li>
        </ul>
        <div class="tw-flex tw-flex-wrap tw-items-center tw-justify-end tw-gap-2.5">
          <span v-if="gMsg" :class="gOk ? 'tw-text-green-600' : 'tw-text-red-600'" class="tw-text-[13px]">{{ gMsg }}</span>
          <button type="button" class="btn sm ghost" :disabled="busy || !gh.ready" @click="testGh">Kiểm tra kết nối</button>
          <button type="button" class="btn sm" :disabled="busy" @click="saveGh">Lưu cấu hình GHN</button>
        </div>
      </template>
    </section>

    <!-- ===== GHTK ===== -->
    <section class="sc-card">
      <div class="sc-card-head tw-items-center">
        <h2 class="sc-card-title">Đơn Vị Vận Chuyển Giao Hàng Tiết Kiệm (GHTK)</h2>
        <span class="tw-text-[13px] tw-font-semibold" :class="tk?.ready ? 'tw-text-green-600' : 'tw-text-amber-700'">
          {{ !tk ? '' : tk.ready ? (tk.sandbox ? '● Đã kết nối (staging)' : '● Đã kết nối') : tk.enabled ? '● Chưa kết nối: dùng vận chuyển mô phỏng' : '● Đang tắt: dùng vận chuyển mô phỏng' }}
        </span>
      </div>
      <div v-if="!tk" class="sc-empty">Đang tải...</div>
      <template v-else>
        <div class="tw-grid tw-grid-cols-1 tw-gap-3 md:tw-grid-cols-3">
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">API Token<input v-model="t.token" type="password" autocomplete="new-password"
                 :placeholder="tk.tokenSet ? '•••••••• (đã lưu, nhập để thay)' : 'Token GHTK'" /></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">Mã đối tác (X-Client-Source)<input v-model.trim="t.partnerCode" placeholder="VD: S123456" /></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500"><span>Trạng thái</span><span class="tw-flex tw-h-9 tw-items-center tw-gap-1.5 tw-text-neutral-800"><input v-model="t.enabled" type="checkbox" class="!tw-w-auto" /> Dùng GHTK thật cho đơn GHTK</span></label>
          <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500 md:tw-col-span-3">URL API<input v-model.trim="t.apiUrl" placeholder="https://services-staging.ghtklab.com" /></label>
        </div>
        <dl class="tw-my-3.5 tw-grid tw-grid-cols-1 tw-gap-x-3 tw-gap-y-1.5 tw-text-[13px] md:tw-grid-cols-[130px_1fr]">
          <dt class="tw-text-neutral-500">Webhook</dt><dd class="tw-m-0 tw-break-all"><code class="tw-rounded tw-bg-neutral-100 tw-px-1.5 tw-py-px tw-text-xs">&lt;địa chỉ backend công khai&gt;{{ tk.webhookPath }}</code> — gửi cho GHTK để nhận trạng thái đơn</dd>
          <dt class="tw-text-neutral-500">Nguồn cấu hình</dt><dd class="tw-m-0 tw-break-all">{{ SOURCE[tk.source] }}</dd>
        </dl>
        <ul class="tw-mb-3 tw-mt-1.5 tw-pl-[18px] tw-text-xs tw-leading-relaxed tw-text-neutral-400">
          <li>Khi đã kết nối: phí ship GHTK lấy từ API GHTK (Tiết kiệm = đường bộ, Nhanh = đường bay); địa chỉ GHTK không phục vụ thì ẩn lựa chọn GHTK.</li>
          <li>Bấm "Chuẩn bị hàng" sẽ tạo vận đơn GHTK thật (thu hộ COD, khai giá trị hàng); hình thức "Gửi tại bưu cục" được gửi sang GHTK.</li>
          <li>Lấy API Token và mã đối tác trong trang khách hàng GHTK (mục Cấu hình API). Môi trường thử nghiệm: services-staging.ghtklab.com. Token được mã hóa khi lưu.</li>
        </ul>
        <div class="tw-flex tw-flex-wrap tw-items-center tw-justify-end tw-gap-2.5">
          <span v-if="tMsg" :class="tOk ? 'tw-text-green-600' : 'tw-text-red-600'" class="tw-text-[13px]">{{ tMsg }}</span>
          <button type="button" class="btn sm ghost" :disabled="busy || !tk.ready" @click="testTk">Kiểm tra kết nối</button>
          <button type="button" class="btn sm" :disabled="busy" @click="saveTk">Lưu cấu hình GHTK</button>
        </div>
      </template>
    </section>

    <!-- ===== social sign-in ===== -->
    <section class="sc-card">
      <div class="sc-card-head tw-items-center">
        <h2 class="sc-card-title">Đăng Nhập Bằng Mạng Xã Hội (OAuth2)</h2>
        <span class="tw-text-[13px] tw-font-semibold" :class="readyCount ? 'tw-text-green-600' : 'tw-text-amber-700'">
          {{ !so ? '' : readyCount ? `● Đang bật ${readyCount}/${so.providers.length}` : '● Chưa cấu hình' }}
        </span>
      </div>
      <div v-if="!so" class="sc-empty">Đang tải...</div>
      <template v-else>
        <label class="tw-mb-3 tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">Địa chỉ backend công khai (tên miền hoặc ngrok, để trống khi chỉ chạy web trên máy này)
          <input v-model.trim="s.publicUrl" placeholder="https://abc-123.ngrok-free.app" /></label>
        <div v-for="p in s.providers" :key="p.id" class="tw-mb-3 tw-rounded tw-border tw-border-neutral-200 tw-p-3">
          <div class="tw-mb-2 tw-flex tw-items-center tw-gap-2">
            <SocialIcon :provider="p.id" />
            <b>{{ p.name }}</b>
            <span class="tw-text-xs" :class="info(p.id).ready ? 'tw-text-green-600' : 'tw-text-neutral-400'">{{ info(p.id).ready ? '● Đang hoạt động' : '● Chưa hoạt động' }}</span>
            <span class="tw-flex-1"></span>
            <label class="tw-flex tw-items-center tw-gap-1.5 tw-text-[13px]"><input v-model="p.enabled" type="checkbox" class="!tw-w-auto" /> Cho phép</label>
          </div>
          <div class="tw-grid tw-grid-cols-1 tw-gap-3 md:tw-grid-cols-2">
            <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">{{ p.id === 'facebook' ? 'App ID' : 'Client ID' }}<input v-model.trim="p.clientId" autocomplete="off" /></label>
            <label class="tw-flex tw-flex-col tw-gap-1 tw-text-[13px] tw-text-neutral-500">{{ p.id === 'facebook' ? 'App Secret' : 'Client Secret' }}<input v-model="p.clientSecret" type="password" autocomplete="new-password"
                   :placeholder="info(p.id).secretSet ? '•••••••• (đã lưu, nhập để thay)' : 'Secret'" /></label>
          </div>
          <p class="tw-mb-0 tw-mt-2 tw-break-all tw-text-xs tw-text-neutral-500">
            Callback URL cần khai báo: <code class="tw-rounded tw-bg-neutral-100 tw-px-1.5 tw-py-px">{{ info(p.id).callbackUrl }}</code>
            · <a :href="info(p.id).consoleUrl" target="_blank" rel="noopener" class="tw-text-blue-600">Tạo khóa</a>
            · Nguồn: {{ SOURCE[info(p.id).source] }}
          </p>
        </div>
        <ul class="tw-mb-3 tw-mt-1.5 tw-pl-[18px] tw-text-xs tw-leading-relaxed tw-text-neutral-400">
          <li>Nút "Tiếp tục với ..." chỉ hiện trên trang đăng nhập (web và app) khi nhà cung cấp đó đã đủ khóa và được cho phép.</li>
          <li>App điện thoại cần địa chỉ công khai https: Google và Facebook không chấp nhận callback về IP nội bộ (10.0.2.2, 192.168...).</li>
          <li>Để mọi người dùng được: Google → OAuth consent screen → "Publish app" (chế độ Testing chỉ cho 100 người thử); Facebook → chuyển ứng dụng sang chế độ Live (cần URL chính sách quyền riêng tư: /policies/privacy).</li>
        </ul>
        <div class="tw-flex tw-flex-wrap tw-items-center tw-justify-end tw-gap-2.5">
          <span v-if="sMsg" :class="sOk ? 'tw-text-green-600' : 'tw-text-red-600'" class="tw-text-[13px]">{{ sMsg }}</span>
          <button type="button" class="btn sm" :disabled="busy" @click="saveSo">Lưu cấu hình đăng nhập</button>
        </div>
      </template>
    </section>

    <!-- ===== all carriers ===== -->
    <section class="sc-card">
      <div class="sc-card-head"><h2 class="sc-card-title">Tất Cả Đơn Vị Vận Chuyển</h2>
        <span class="sc-card-sub">Người bán chọn đơn vị giao trong Chính sách shop</span></div>
      <div class="sc-table-wrap">
        <table class="sc-table">
          <thead><tr><th>Đơn vị</th><th>Dịch vụ</th><th>Đặc điểm</th><th>Phí & hành trình</th></tr></thead>
          <tbody>
            <tr v-for="c in carriers" :key="c.code">
              <td><b>{{ c.name }}</b> <span class="tw-text-xs tw-text-neutral-400">{{ c.code }}</span></td>
              <td>{{ c.methods.join(', ') }}</td>
              <td class="tw-text-[13px] tw-text-neutral-500">{{ c.note }}</td>
              <td class="tw-text-[13px]">
                <span v-if="c.connected" class="tw-font-semibold tw-text-green-600">API thật (đã kết nối)</span>
                <span v-else-if="c.api" class="tw-text-amber-700">Có API, chưa kết nối: đang mô phỏng</span>
                <span v-else class="tw-text-neutral-500">Mô phỏng</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import SocialIcon from '../../components/auth/SocialIcon.vue'
import { socialLoginConfig, saveSocialLoginConfig, vnpayConfig, saveVnpayConfig, walletGatewayConfig, saveWalletGatewayConfig, testWalletGateway, ghnConfig, saveGhnConfig, testGhn, carrierConfig, saveCarrierConfig, testCarrier, shippingCarriers } from '../../api/admin'
import { extractError } from '../../utils/apiError'

const SOURCE = { ADMIN: 'Trang quản trị', ENV: 'Biến môi trường', NONE: 'Chưa cấu hình' }

// MoMo / ZaloPay: same form, different key names
const WALLET_GATEWAYS = [
  { id: 'momo', name: 'MoMo', idLabel: 'Partner code', idHint: 'VD: MOMOXXXX20240101', secretLabel: 'Secret key', endpoint: 'https://test-payment.momo.vn',
    help: 'Đăng ký tài khoản doanh nghiệp thử nghiệm tại business.momo.vn (mục Tích hợp, môi trường Test) để nhận Partner code, Access key và Secret key.' },
  { id: 'zalopay', name: 'ZaloPay', idLabel: 'App ID', idHint: 'VD: 2553', secretLabel: 'Key1 (tạo giao dịch)', endpoint: 'https://sb-openapi.zalopay.vn',
    help: 'Đăng ký merchant sandbox tại trang dành cho nhà phát triển của ZaloPay (docs.zalopay.vn) để nhận App ID, Key1 và Key2.' }
]
const wc = ref({})
const wf = ref({ momo: {}, zalopay: {} })
const wMsg = ref({})
const wOk = ref({})
function fillWallet(id, c) {
  wc.value = { ...wc.value, [id]: c }
  wf.value[id] = { enabled: c.enabled, id: c.id || '', access: c.access || '', secret: '', key2: '', endpoint: c.endpoint }
}
async function saveWallet(wg) {
  busy.value = true
  wMsg.value[wg.id] = ''
  try {
    const body = { ...wf.value[wg.id] }
    if (!body.secret) delete body.secret
    if (!body.key2) delete body.key2
    fillWallet(wg.id, (await saveWalletGatewayConfig(wg.id, body)).data)
    wOk.value[wg.id] = true
    wMsg.value[wg.id] = 'Đã lưu cấu hình ' + wg.name
  } catch (e) {
    wOk.value[wg.id] = false
    wMsg.value[wg.id] = extractError(e)
  } finally {
    busy.value = false
  }
}
async function testWallet(wg) {
  busy.value = true
  wMsg.value[wg.id] = ''
  try {
    const { data } = await testWalletGateway(wg.id)
    wOk.value[wg.id] = data.ok
    wMsg.value[wg.id] = data.message
  } catch (e) {
    wOk.value[wg.id] = false
    wMsg.value[wg.id] = extractError(e)
  } finally {
    busy.value = false
  }
}

const vn = ref(null)
const gh = ref(null)
const v = ref({})
const g = ref({})
const busy = ref(false)
const vMsg = ref('')
const vOk = ref(true)
const gMsg = ref('')
const gOk = ref(true)
const tk = ref(null)
const t = ref({})
const tMsg = ref('')
const tOk = ref(true)
const carriers = ref([])
const so = ref(null)
const s = ref({ publicUrl: '', providers: [] })
const sMsg = ref('')
const sOk = ref(true)
const readyCount = computed(() => so.value?.providers.filter((p) => p.ready).length || 0)
const info = (id) => so.value?.providers.find((p) => p.id === id) || {}

function fillSo(c) {
  so.value = c
  s.value = { publicUrl: c.publicUrl || '', providers: c.providers.map((p) => ({ id: p.id, name: p.name, enabled: p.enabled, clientId: p.clientId || '', clientSecret: '' })) }
}

async function saveSo() {
  busy.value = true
  sMsg.value = ''
  try {
    const body = { publicUrl: s.value.publicUrl || null, providers: s.value.providers.map(({ name, clientSecret, ...p }) => (clientSecret ? { ...p, clientSecret } : p)) }
    fillSo((await saveSocialLoginConfig(body)).data)
    sOk.value = true
    sMsg.value = 'Đã lưu cấu hình đăng nhập mạng xã hội'
  } catch (e) {
    sOk.value = false
    sMsg.value = extractError(e)
  } finally {
    busy.value = false
  }
}

function fillVn(c) {
  vn.value = c
  v.value = { enabled: c.enabled, tmnCode: c.tmnCode || '', hashSecret: '', payUrl: c.payUrl, apiUrl: c.apiUrl }
}
function fillGh(c) {
  gh.value = c
  g.value = { enabled: c.enabled, shopId: c.shopId || '', token: '', apiUrl: c.apiUrl }
}

function fillTk(c) {
  tk.value = c
  t.value = { enabled: c.enabled, partnerCode: c.partnerCode || '', token: '', apiUrl: c.apiUrl }
}
const loadCarriers = () => shippingCarriers().then(({ data }) => { carriers.value = data }).catch(() => {})

async function saveTk() {
  busy.value = true
  tMsg.value = ''
  try {
    const body = { ...t.value }
    if (!body.token) delete body.token
    fillTk((await saveCarrierConfig('ghtk', body)).data)
    tOk.value = true
    tMsg.value = 'Đã lưu cấu hình GHTK'
    loadCarriers()
  } catch (e) {
    tOk.value = false
    tMsg.value = extractError(e)
  } finally {
    busy.value = false
  }
}

async function testTk() {
  busy.value = true
  tMsg.value = ''
  try {
    tMsg.value = (await testCarrier('ghtk')).data.message
    tOk.value = true
  } catch (e) {
    tOk.value = false
    tMsg.value = extractError(e)
  } finally {
    busy.value = false
  }
}

async function saveVn() {
  busy.value = true
  vMsg.value = ''
  try {
    const body = { ...v.value }
    if (!body.hashSecret) delete body.hashSecret
    fillVn((await saveVnpayConfig(body)).data)
    vOk.value = true
    vMsg.value = 'Đã lưu cấu hình VNPay'
  } catch (e) {
    vOk.value = false
    vMsg.value = extractError(e)
  } finally {
    busy.value = false
  }
}

async function saveGh() {
  busy.value = true
  gMsg.value = ''
  try {
    const body = { ...g.value }
    if (!body.token) delete body.token
    fillGh((await saveGhnConfig(body)).data)
    gOk.value = true
    gMsg.value = 'Đã lưu cấu hình GHN'
    loadCarriers()
  } catch (e) {
    gOk.value = false
    gMsg.value = extractError(e)
  } finally {
    busy.value = false
  }
}

async function testGh() {
  busy.value = true
  gMsg.value = ''
  try {
    gMsg.value = (await testGhn()).data.message
    gOk.value = true
  } catch (e) {
    gOk.value = false
    gMsg.value = extractError(e)
  } finally {
    busy.value = false
  }
}

onMounted(async () => {
  const [a, b, c, d] = await Promise.allSettled([vnpayConfig(), ghnConfig(), carrierConfig('ghtk'), socialLoginConfig()])
  if (d.status === 'fulfilled') fillSo(d.value.data)
  if (a.status === 'fulfilled') fillVn(a.value.data)
  if (b.status === 'fulfilled') fillGh(b.value.data)
  if (c.status === 'fulfilled') fillTk(c.value.data)
  for (const wg of WALLET_GATEWAYS) walletGatewayConfig(wg.id).then(({ data }) => fillWallet(wg.id, data)).catch(() => {})
  loadCarriers()
})
</script>
