package com.marketplace.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketplace.backend.entity.*;
import com.marketplace.backend.exception.ApiException;
import com.marketplace.backend.repository.OrderRepository;
import com.marketplace.backend.repository.PlatformSettingRepository;
import com.marketplace.backend.security.CurrentUser;
import com.marketplace.backend.security.SecretCipher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * The MoMo and ZaloPay gateways (sandbox or production), for checkouts paid with an e-wallet:
 *  - payUrl(): creates the payment on the gateway and returns its page (MoMo payUrl / ZaloPay order_url);
 *  - check(): the buyer is back on the shop: asks the gateway (server to server) whether it was paid;
 *  - momoIpn() / zaloCallback(): the gateway's own confirmation, signature checked (needs a public address);
 *  - query(): used before an unpaid checkout is cancelled.
 * Without the gateway's keys the e-wallet stays the simulated one (PaymentService.pay).
 * Keys come from the admin page (secrets encrypted), falling back to MOMO_* / ZALOPAY_* variables.
 */
@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class EWalletGatewayService {

    public static final String MOMO = "MOMO", ZALOPAY = "ZALOPAY";
    static final String MOMO_SANDBOX = "https://test-payment.momo.vn", ZALO_SANDBOX = "https://sb-openapi.zalopay.vn";
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final OrderRepository orderRepository;
    private final PlatformSettingRepository settings;
    private final SecretCipher cipher;
    private final TrackingService trackingService;
    private final PlatformConfig config;
    private final AdminAuditService auditService;
    private final WebClient webClient;
    private final com.marketplace.backend.security.SocialLoginSettings publicUrl;

    @Value("${MOMO_PARTNER_CODE:}") private String envMomoPartner;
    @Value("${MOMO_ACCESS_KEY:}") private String envMomoAccess;
    @Value("${MOMO_SECRET_KEY:}") private String envMomoSecret;
    @Value("${ZALOPAY_APP_ID:}") private String envZaloApp;
    @Value("${ZALOPAY_KEY1:}") private String envZaloKey1;
    @Value("${ZALOPAY_KEY2:}") private String envZaloKey2;
    @Value("${app.frontend-url:http://localhost:5173}") private String frontendUrl;

    /** id: partnerCode / app_id; access: MoMo accessKey (ZaloPay: unused); secret: MoMo secretKey / ZaloPay key1; key2: ZaloPay key2. */
    record Keys(String provider, boolean enabled, String id, String access, String secret, String key2, String endpoint, String source) {
        boolean ready() {
            boolean base = enabled && filled(id) && filled(secret);
            return MOMO.equals(provider) ? base && filled(access) : base && filled(key2);
        }

        boolean sandbox() {
            return endpoint.contains("test-payment") || endpoint.contains("sb-openapi");
        }

        private static boolean filled(String s) {
            return s != null && !s.isBlank();
        }
    }

    /** Was the e-wallet result reported by the gateway: paid (with its transaction number), still open, or failed? */
    record Result(String state, String transactionNo, BigDecimal amount, String message) {
        static final String PAID = "PAID", OPEN = "OPEN", FAILED = "FAILED";
    }

    // ==================== paying ====================

    /** Is this wallet (MOMO / ZALOPAY) connected to its real gateway? */
    @Transactional(readOnly = true)
    public boolean available(String provider) {
        return provider != null && (MOMO.equals(provider) || ZALOPAY.equals(provider)) && keys(provider).ready();
    }

    /** The gateway page for this checkout (a new reference each attempt). */
    public Map<String, Object> payUrl(String checkoutCode) {
        List<Order> orders = mine(checkoutCode);
        Payment first = orders.get(0).getPayment();
        if (first.getMethod() != PaymentMethod.E_WALLET || !available(first.getProvider())) throw bad("Đơn hàng không thanh toán qua cổng ví điện tử");
        if (orders.stream().anyMatch(o -> o.getStatus() != OrderStatus.AWAITING_PAYMENT)) throw bad("Giao dịch đã được xử lý hoặc đã hết hạn");
        LocalDateTime expires = orders.get(0).getCreatedAt().plusMinutes(config.paymentWindowMinutes());
        if (expires.isBefore(LocalDateTime.now())) throw bad("Đã quá thời hạn thanh toán");

        Keys k = keys(first.getProvider());
        BigDecimal amount = total(orders);
        String returnUrl = frontendUrl + "/payment/" + checkoutCode + "?from=gateway";
        String suffix = String.valueOf(System.currentTimeMillis() % 100000);
        String ref, url;
        if (MOMO.equals(k.provider())) {
            ref = checkoutCode + "-" + suffix;
            url = momoCreate(k, ref, amount, "Thanh toán đơn hàng " + checkoutCode, returnUrl);
        } else {
            // ZaloPay wants the Vietnamese date first: yyMMdd_<our id>
            ref = LocalDateTime.now(VN).format(DateTimeFormatter.ofPattern("yyMMdd")) + "_" + checkoutCode + "-" + suffix;
            url = zaloCreate(k, ref, amount, "Shoppi - Thanh toán đơn hàng " + checkoutCode, returnUrl, CurrentUser.id());
        }
        orders.forEach(o -> {
            o.getPayment().setGatewayTxnRef(ref);
            o.getPayment().setGatewayMessage(null);
        });
        return AdminUserService.map("url", url, "txnRef", ref, "amount", amount, "expiresAt", expires);
    }

    /** The buyer is back from the wallet: the gateway is asked, the checkout confirmed when it was paid. */
    public void check(String checkoutCode) {
        List<Order> orders = mine(checkoutCode);
        Payment p = orders.get(0).getPayment();
        if (p.getMethod() != PaymentMethod.E_WALLET || p.getGatewayTxnRef() == null) return;
        if (orders.stream().noneMatch(o -> o.getStatus() == OrderStatus.AWAITING_PAYMENT)) return;
        settle(p.getProvider(), p.getGatewayTxnRef());
    }

    /** For the expiry job: was this checkout paid on the gateway after all? */
    @Transactional(noRollbackFor = Exception.class)
    public void query(Order o) {
        Payment p = o.getPayment();
        if (p == null || p.getMethod() != PaymentMethod.E_WALLET || p.getGatewayTxnRef() == null || !available(p.getProvider())) return;
        settle(p.getProvider(), p.getGatewayTxnRef());
    }

    private void settle(String provider, String ref) {
        if (!available(provider)) return;
        Keys k = keys(provider);
        Result r = MOMO.equals(provider) ? momoQuery(k, ref) : zaloQuery(k, ref);
        if (r == null) return;
        List<Order> orders = byRef(provider, ref);
        if (orders.isEmpty()) return;
        if (Result.PAID.equals(r.state())) {
            if (r.amount() != null && r.amount().compareTo(total(orders)) != 0) {
                log.warn("{} {}: amount {} does not match {}", provider, ref, r.amount(), total(orders));
                return;
            }
            confirm(orders, provider, r.transactionNo());
        } else if (Result.FAILED.equals(r.state())) {
            orders.forEach(o -> o.getPayment().setGatewayMessage(cut(r.message(), 120)));
        }
    }

    // ==================== gateway callbacks (public) ====================

    /** MoMo's IPN (JSON body, signed with the secret key). */
    public void momoIpn(Map<String, Object> body) {
        Keys k = keys(MOMO);
        if (!k.ready()) return;
        String raw = "accessKey=" + k.access() + "&amount=" + s(body.get("amount")) + "&extraData=" + s(body.get("extraData"))
                + "&message=" + s(body.get("message")) + "&orderId=" + s(body.get("orderId")) + "&orderInfo=" + s(body.get("orderInfo"))
                + "&orderType=" + s(body.get("orderType")) + "&partnerCode=" + s(body.get("partnerCode")) + "&payType=" + s(body.get("payType"))
                + "&requestId=" + s(body.get("requestId")) + "&responseTime=" + s(body.get("responseTime")) + "&resultCode=" + s(body.get("resultCode"))
                + "&transId=" + s(body.get("transId"));
        if (!same(hmac(k.secret(), raw), s(body.get("signature")))) {
            log.warn("MoMo IPN with a bad signature for {}", body.get("orderId"));
            return;
        }
        List<Order> orders = byRef(MOMO, s(body.get("orderId")));
        if (orders.isEmpty()) return;
        if ("0".equals(s(body.get("resultCode"))) && new BigDecimal(s(body.get("amount"))).compareTo(total(orders)) == 0) {
            confirm(orders, MOMO, s(body.get("transId")));
        } else if (!"0".equals(s(body.get("resultCode")))) {
            orders.forEach(o -> o.getPayment().setGatewayMessage(cut(s(body.get("message")), 120)));
        }
    }

    /** ZaloPay's callback: { data, mac = HMAC(key2, data), type }; answers in ZaloPay's format. */
    public Map<String, Object> zaloCallback(Map<String, Object> body) {
        Keys k = keys(ZALOPAY);
        try {
            if (!k.ready()) return Map.of("return_code", 0, "return_message", "not configured");
            String data = s(body.get("data"));
            if (!same(hmac(k.key2(), data), s(body.get("mac")))) return Map.of("return_code", -1, "return_message", "mac not equal");
            JsonNode d = JSON.readTree(data);
            List<Order> orders = byRef(ZALOPAY, d.path("app_trans_id").asText());
            if (!orders.isEmpty() && BigDecimal.valueOf(d.path("amount").asLong()).compareTo(total(orders)) == 0) {
                confirm(orders, ZALOPAY, d.path("zp_trans_id").asText(null));
            }
            return Map.of("return_code", 1, "return_message", "success");
        } catch (Exception e) {
            log.warn("ZaloPay callback failed: {}", e.getMessage());
            return Map.of("return_code", 0, "return_message", "error");   // ZaloPay retries
        }
    }

    private void confirm(List<Order> orders, String provider, String transactionNo) {
        LocalDateTime now = LocalDateTime.now();
        String name = MOMO.equals(provider) ? "ví MoMo" : "ZaloPay";
        for (Order o : orders) {
            Payment p = o.getPayment();
            if (p.getStatus() == PaymentStatus.PAID) continue;   // return + callback both arrive: once is enough
            p.setStatus(PaymentStatus.PAID);
            p.setPaidAt(now);
            p.setTransactionId(transactionNo);
            p.setGatewayTransactionNo(cut(transactionNo, 30));
            p.setGatewayPayDate(LocalDateTime.now(VN).format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss")));
            if (o.getStatus() != OrderStatus.AWAITING_PAYMENT) {
                // paid after the checkout was cancelled: kept cancelled, finance refunds it
                p.setGatewayMessage("Thanh toán đến sau khi đơn đã hủy – cần hoàn tiền");
                continue;
            }
            p.setGatewayMessage(null);
            o.setStatus(OrderStatus.PENDING);
            trackingService.add(o, "PAID", "Thanh toán thành công qua " + name, null);
        }
    }

    // ==================== MoMo API (v2) ====================

    private String momoCreate(Keys k, String orderId, BigDecimal amount, String info, String returnUrl) {
        String ipn = ipnBase() + "/api/payments/momo/ipn";
        String requestType = "payWithMethod";   // the buyer picks MoMo wallet, ATM or card on MoMo's page
        long amt = amount.longValueExact();
        String raw = "accessKey=" + k.access() + "&amount=" + amt + "&extraData=&ipnUrl=" + ipn + "&orderId=" + orderId
                + "&orderInfo=" + info + "&partnerCode=" + k.id() + "&redirectUrl=" + returnUrl + "&requestId=" + orderId
                + "&requestType=" + requestType;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("partnerCode", k.id());
        body.put("requestId", orderId);
        body.put("amount", amt);
        body.put("orderId", orderId);
        body.put("orderInfo", info);
        body.put("redirectUrl", returnUrl);
        body.put("ipnUrl", ipn);
        body.put("requestType", requestType);
        body.put("extraData", "");
        body.put("lang", "vi");
        body.put("signature", hmac(k.secret(), raw));
        JsonNode r = postJson(k.endpoint() + "/v2/gateway/api/create", body);
        if (r == null) throw new ApiException("Không kết nối được cổng MoMo, vui lòng thử lại", HttpStatus.BAD_GATEWAY);
        if (r.path("resultCode").asInt(-1) != 0 || r.path("payUrl").asText("").isEmpty()) {
            throw new ApiException("MoMo từ chối tạo giao dịch: " + r.path("message").asText("lỗi không xác định"), HttpStatus.BAD_GATEWAY);
        }
        return r.path("payUrl").asText();
    }

    private Result momoQuery(Keys k, String orderId) {
        String requestId = orderId + "-q" + (System.currentTimeMillis() % 1000);
        String raw = "accessKey=" + k.access() + "&orderId=" + orderId + "&partnerCode=" + k.id() + "&requestId=" + requestId;
        JsonNode r = postJson(k.endpoint() + "/v2/gateway/api/query", Map.of("partnerCode", k.id(), "requestId", requestId,
                "orderId", orderId, "lang", "vi", "signature", hmac(k.secret(), raw)));
        if (r == null) return null;
        int code = r.path("resultCode").asInt(-1);
        BigDecimal amount = r.has("amount") ? BigDecimal.valueOf(r.path("amount").asLong()) : null;
        if (code == 0) return new Result(Result.PAID, r.path("transId").asText(null), amount, null);
        // 1000: created, not paid yet; 7000 / 7002: being processed
        if (code == 1000 || code == 7000 || code == 7002) return new Result(Result.OPEN, null, amount, null);
        return new Result(Result.FAILED, null, amount, r.path("message").asText("Thanh toán MoMo không thành công"));
    }

    // ==================== ZaloPay API (v2) ====================

    private String zaloCreate(Keys k, String appTransId, BigDecimal amount, String description, String returnUrl, Long userId) {
        String appUser = "buyer" + userId;
        long appTime = System.currentTimeMillis();
        long amt = amount.longValueExact();
        String embed;
        try {
            embed = JSON.writeValueAsString(Map.of("redirecturl", returnUrl));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        String item = "[]";
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("app_id", k.id());
        form.add("app_user", appUser);
        form.add("app_trans_id", appTransId);
        form.add("app_time", String.valueOf(appTime));
        form.add("amount", String.valueOf(amt));
        form.add("item", item);
        form.add("embed_data", embed);
        form.add("description", description);
        form.add("bank_code", "");
        form.add("callback_url", ipnBase() + "/api/payments/zalopay/callback");
        form.add("mac", hmac(k.secret(), k.id() + "|" + appTransId + "|" + appUser + "|" + amt + "|" + appTime + "|" + embed + "|" + item));
        JsonNode r = postForm(k.endpoint() + "/v2/create", form);
        if (r == null) throw new ApiException("Không kết nối được cổng ZaloPay, vui lòng thử lại", HttpStatus.BAD_GATEWAY);
        if (r.path("return_code").asInt(-1) != 1 || r.path("order_url").asText("").isEmpty()) {
            String why = r.path("sub_return_message").asText(r.path("return_message").asText("lỗi không xác định"));
            throw new ApiException("ZaloPay từ chối tạo giao dịch: " + why, HttpStatus.BAD_GATEWAY);
        }
        return r.path("order_url").asText();
    }

    private Result zaloQuery(Keys k, String appTransId) {
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("app_id", k.id());
        form.add("app_trans_id", appTransId);
        form.add("mac", hmac(k.secret(), k.id() + "|" + appTransId + "|" + k.secret()));
        JsonNode r = postForm(k.endpoint() + "/v2/query", form);
        if (r == null) return null;
        int code = r.path("return_code").asInt(-1);
        BigDecimal amount = r.has("amount") ? BigDecimal.valueOf(r.path("amount").asLong()) : null;
        if (code == 1) return new Result(Result.PAID, r.path("zp_trans_id").asText(null), amount, null);
        // 3: not paid yet / processing; 2 with a sub code of a wrong request is our fault, not the buyer's
        if (code == 3 || r.path("is_processing").asBoolean(false)) return new Result(Result.OPEN, null, amount, null);
        if (code == 2 && r.path("sub_return_code").asInt(0) == -402) {
            log.warn("ZaloPay query rejected (keys?): {}", r.path("sub_return_message").asText());
            return null;
        }
        return new Result(Result.FAILED, null, amount, r.path("sub_return_message").asText(r.path("return_message").asText("Thanh toán ZaloPay không thành công")));
    }

    // ==================== admin settings ====================

    @Transactional(readOnly = true)
    public Map<String, Object> config(String provider) {
        Keys k = keys(norm(provider));
        String ipnPath = MOMO.equals(k.provider()) ? "/api/payments/momo/ipn" : "/api/payments/zalopay/callback";
        return AdminUserService.map("provider", k.provider(), "enabled", k.enabled(), "id", k.id(), "access", k.access(),
                "secretSet", Keys.filled(k.secret()), "key2Set", Keys.filled(k.key2()), "endpoint", k.endpoint(),
                "ready", k.ready(), "sandbox", k.sandbox(), "source", k.source(),
                "returnUrl", frontendUrl + "/payment/<mã giao dịch>?from=gateway",
                "ipnUrl", Objects.requireNonNullElse(publicUrl.publicUrl(), "<địa chỉ backend công khai>") + ipnPath);
    }

    /** MoMo: { enabled, id (partnerCode), access (accessKey), secret?, endpoint? }; ZaloPay: { enabled, id (app_id), secret? (key1), key2?, endpoint? } */
    public Map<String, Object> update(String provider, Map<String, Object> body) {
        String p = norm(provider);
        String pre = prefix(p);
        String id = str(body.get("id")), access = str(body.get("access")), endpoint = str(body.get("endpoint"));
        if (id != null && !id.matches("[A-Za-z0-9_]{2,40}")) throw bad(MOMO.equals(p) ? "Partner code không hợp lệ" : "App ID không hợp lệ");
        if (access != null && !access.matches("[A-Za-z0-9]{4,60}")) throw bad("Access key không hợp lệ");
        if (endpoint != null && !endpoint.matches("https://[^\\s/]{4,100}")) throw bad("Địa chỉ cổng phải là https://tên-miền (không có đường dẫn)");
        put(pre + "enabled", String.valueOf(!Boolean.FALSE.equals(body.get("enabled"))));
        put(pre + "id", id);
        if (MOMO.equals(p)) put(pre + "access", access);
        put(pre + "endpoint", endpoint);
        String secret = str(body.get("secret")), key2 = str(body.get("key2"));
        if (secret != null) {
            if (secret.length() < 8 || secret.length() > 100) throw bad("Khóa bí mật không hợp lệ");
            put(pre + "secret", cipher.encrypt(secret));
        }
        if (key2 != null && ZALOPAY.equals(p)) {
            if (key2.length() < 8 || key2.length() > 100) throw bad("Key2 không hợp lệ");
            put(pre + "key2", cipher.encrypt(key2));
        }
        auditService.log("UPDATE_PAYMENT_GATEWAY", "SETTING", null, MOMO.equals(p) ? "Cổng MoMo" : "Cổng ZaloPay",
                (Boolean.FALSE.equals(body.get("enabled")) ? "Tắt" : "Bật") + (id != null ? " · " + id : "")
                        + (secret != null || key2 != null ? " · đổi khóa bí mật" : ""));
        return config(p);
    }

    /** Admin "Kiểm tra kết nối": asks the gateway about a reference that does not exist; a signed answer means the keys work. */
    public Map<String, Object> test(String provider) {
        String p = norm(provider);
        Keys k = keys(p);
        if (!k.ready()) return AdminUserService.map("ok", false, "message", "Chưa đủ thông tin kết nối");
        if (MOMO.equals(p)) {
            String id = "TEST" + System.currentTimeMillis();
            String raw = "accessKey=" + k.access() + "&orderId=" + id + "&partnerCode=" + k.id() + "&requestId=" + id;
            JsonNode r = postJson(k.endpoint() + "/v2/gateway/api/query", Map.of("partnerCode", k.id(), "requestId", id, "orderId", id,
                    "lang", "vi", "signature", hmac(k.secret(), raw)));
            if (r == null) return AdminUserService.map("ok", false, "message", "Không kết nối được tới MoMo");
            int code = r.path("resultCode").asInt(-1);
            // 42: order not found = the request was accepted; 11 / 13 / 1001...: keys or access refused
            boolean ok = code == 42 || code == 0 || code == 1000;
            return AdminUserService.map("ok", ok, "message", ok ? "Kết nối MoMo thành công" : "MoMo: " + r.path("message").asText() + " (mã " + code + ")");
        }
        String id = LocalDateTime.now(VN).format(DateTimeFormatter.ofPattern("yyMMdd")) + "_TEST" + System.currentTimeMillis();
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("app_id", k.id());
        form.add("app_trans_id", id);
        form.add("mac", hmac(k.secret(), k.id() + "|" + id + "|" + k.secret()));
        JsonNode r = postForm(k.endpoint() + "/v2/query", form);
        if (r == null) return AdminUserService.map("ok", false, "message", "Không kết nối được tới ZaloPay");
        boolean badKeys = r.path("sub_return_code").asInt(0) == -402 || r.path("sub_return_code").asInt(0) == -401;
        return AdminUserService.map("ok", !badKeys, "message", badKeys
                ? "ZaloPay: " + r.path("sub_return_message").asText("sai App ID hoặc key1")
                : "Kết nối ZaloPay thành công");
    }

    // ==================== helpers ====================

    Keys keys(String provider) {
        String pre = prefix(provider);
        boolean admin = get(pre + "id") != null;
        String defaultEndpoint = MOMO.equals(provider) ? MOMO_SANDBOX : ZALO_SANDBOX;
        String id = admin ? get(pre + "id") : MOMO.equals(provider) ? envMomoPartner : envZaloApp;
        String access = MOMO.equals(provider) ? (admin ? get(pre + "access") : envMomoAccess) : null;
        String secret = admin ? cipher.decrypt(get(pre + "secret")) : MOMO.equals(provider) ? envMomoSecret : envZaloKey1;
        String key2 = ZALOPAY.equals(provider) ? (admin ? cipher.decrypt(get(pre + "key2")) : envZaloKey2) : null;
        String source = admin ? "ADMIN" : Keys.filled(id) ? "ENV" : "NONE";
        return new Keys(provider, !"false".equals(get(pre + "enabled")), id, access, secret, key2,
                Objects.requireNonNullElse(get(pre + "endpoint"), defaultEndpoint), source);
    }

    private List<Order> mine(String checkoutCode) {
        List<Order> orders = orderRepository.findByCheckoutCodeAndBuyerId(checkoutCode, CurrentUser.id());
        if (orders.isEmpty()) throw new ApiException("Không tìm thấy giao dịch", HttpStatus.NOT_FOUND);
        return orders;
    }

    /** MoMo: CK...-12345; ZaloPay: 261207_CK...-12345. */
    static String checkoutOf(String provider, String ref) {
        if (ref == null || !ref.contains("-")) return null;
        String s = ZALOPAY.equals(provider) && ref.indexOf('_') > 0 ? ref.substring(ref.indexOf('_') + 1) : ref;
        return s.substring(0, s.lastIndexOf('-'));
    }

    private List<Order> byRef(String provider, String ref) {
        String checkout = checkoutOf(provider, ref);
        if (checkout == null) return List.of();
        return orderRepository.findByCheckoutCode(checkout).stream()
                .filter(o -> o.getPayment() != null && ref.equals(o.getPayment().getGatewayTxnRef())).toList();
    }

    private String ipnBase() {
        String pub = publicUrl.publicUrl();
        return pub != null && !pub.isBlank() ? pub : "http://localhost:8081";
    }

    private JsonNode postJson(String url, Map<String, ?> body) {
        try {
            String raw = webClient.post().uri(url).contentType(MediaType.APPLICATION_JSON).bodyValue(body).retrieve()
                    .bodyToMono(String.class).block(Duration.ofSeconds(30));
            return JSON.readTree(raw);
        } catch (Exception e) {
            log.warn("E-wallet gateway call failed ({}): {}", url, e.getMessage());
            return null;
        }
    }

    private JsonNode postForm(String url, LinkedMultiValueMap<String, String> form) {
        try {
            String raw = webClient.post().uri(url).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(BodyInserters.fromFormData(form)).retrieve().bodyToMono(String.class).block(Duration.ofSeconds(30));
            return JSON.readTree(raw);
        } catch (Exception e) {
            log.warn("E-wallet gateway call failed ({}): {}", url, e.getMessage());
            return null;
        }
    }

    static String hmac(String key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && java.security.MessageDigest.isEqual(a.getBytes(StandardCharsets.US_ASCII),
                b.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    private static BigDecimal total(List<Order> orders) {
        return orders.stream().map(Order::getTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String norm(String provider) {
        String p = provider == null ? "" : provider.toUpperCase(Locale.ROOT);
        if (!MOMO.equals(p) && !ZALOPAY.equals(p)) throw new ApiException("Không có cổng " + provider, HttpStatus.NOT_FOUND);
        return p;
    }

    private static String prefix(String provider) {
        return MOMO.equals(provider) ? "momo." : "zalopay.";
    }

    private String get(String key) {
        return settings.findById(key).map(PlatformSetting::getValue).orElse(null);
    }

    private void put(String key, String value) {
        if (value == null) {
            settings.findById(key).ifPresent(settings::delete);
            return;
        }
        PlatformSetting st = settings.findById(key).orElseGet(PlatformSetting::new);
        st.setKey(key);
        st.setValue(value);
        st.setUpdatedAt(LocalDateTime.now());
        settings.save(st);
    }

    private static String s(Object o) {
        return o == null ? "" : o.toString();
    }

    private static String str(Object o) {
        if (o == null) return null;
        String v = o.toString().trim();
        return v.isEmpty() ? null : v;
    }

    private static String cut(String v, int max) {
        return v == null ? null : v.length() > max ? v.substring(0, max) : v;
    }

    private static ApiException bad(String m) {
        return new ApiException(m, HttpStatus.BAD_REQUEST);
    }
}
