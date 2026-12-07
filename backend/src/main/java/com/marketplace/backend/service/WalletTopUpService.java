package com.marketplace.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.marketplace.backend.entity.ShoppiPayTransaction;
import com.marketplace.backend.entity.WalletTopUp;
import com.marketplace.backend.exception.ApiException;
import com.marketplace.backend.repository.ShoppiPayTransactionRepository;
import com.marketplace.backend.repository.ShoppiPayWalletRepository;
import com.marketplace.backend.repository.WalletTopUpRepository;
import com.marketplace.backend.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Topping up the ShoppiPay wallet through VNPay (sandbox or production, the same settings as order payments):
 *  1. start(): a PENDING top-up and the signed VNPay page; nothing is added yet
 *  2. the buyer pays on VNPay; VNPay sends them back (handleReturn) and confirms server to server (handleIpn), both
 *     on the merchant's one return / IPN address, told apart from orders by the "NAP" reference
 *  3. confirm(): signature and amount checked, the row locked, PAID once, the wallet credited once
 *  4. expireStale(): a top-up left PENDING is asked to VNPay (querydr) before being marked EXPIRED, so a payment
 *     whose IPN never arrived (a server on localhost) is still credited
 */
@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class WalletTopUpService {

    public static final String PREFIX = "NAP";
    static final int PAY_MINUTES = 15;           // VNPay page validity
    static final int EXPIRE_AFTER_MINUTES = 20;  // then asked to VNPay and closed
    static final int MAX_PENDING = 5;            // open top-ups per buyer in the last hour
    private static final DateTimeFormatter REF_TIME = DateTimeFormatter.ofPattern("yyMMddHHmmss");

    private final VnpayService vnpay;
    private final WalletTopUpRepository topUps;
    private final ShoppiPayWalletRepository wallets;
    private final ShoppiPayTransactionRepository transactions;

    public static boolean isTopUp(String txnRef) {
        return txnRef != null && txnRef.startsWith(PREFIX);
    }

    // ==================== buyer ====================

    /** { url, txnRef, amount, expiresAt }: the VNPay page to send the buyer to. */
    public Map<String, Object> start(BigDecimal amount) {
        if (!vnpay.available()) throw new ApiException("Cổng thanh toán VNPay chưa được cấu hình", HttpStatus.SERVICE_UNAVAILABLE);
        ShoppiPayService.checkTopUpAmount(amount);
        Long userId = CurrentUser.id();
        BigDecimal balance = wallets.findById(userId).map(w -> w.getBalance()).orElse(BigDecimal.ZERO);
        if (balance.add(amount).compareTo(ShoppiPayService.MAX_BALANCE) > 0) {
            throw bad("Số dư ví tối đa là " + NotificationService.vnd(ShoppiPayService.MAX_BALANCE));
        }
        if (topUps.countByUserIdAndStatusAndCreatedAtAfter(userId, WalletTopUp.Status.PENDING, LocalDateTime.now().minusHours(1)) >= MAX_PENDING) {
            throw bad("Bạn có quá nhiều lần nạp chưa hoàn tất, vui lòng thử lại sau ít phút");
        }
        String txnRef = PREFIX + LocalDateTime.now().format(REF_TIME) + ThreadLocalRandom.current().nextInt(1000, 10000);
        WalletTopUp t = topUps.save(WalletTopUp.builder().userId(userId).amount(amount).txnRef(txnRef).status(WalletTopUp.Status.PENDING).build());
        LocalDateTime expires = t.getCreatedAt().plusMinutes(PAY_MINUTES);
        String url = vnpay.buildPayUrl(txnRef, amount, "Nap tien vi ShoppiPay " + txnRef, "/account/wallet/vnpay-return", expires);
        return AdminUserService.map("url", url, "txnRef", txnRef, "amount", amount, "expiresAt", expires);
    }

    /** The buyer's own top-up (the app checks it when the buyer comes back from the browser). */
    public Map<String, Object> mine(String txnRef) {
        WalletTopUp t = topUps.findByTxnRef(txnRef).filter(x -> x.getUserId().equals(CurrentUser.id()))
                .orElseThrow(() -> new ApiException("Không tìm thấy giao dịch nạp tiền", HttpStatus.NOT_FOUND));
        // still open (no IPN yet, e.g. a server on localhost): ask VNPay now rather than wait for the scheduler
        if (t.getStatus() == WalletTopUp.Status.PENDING) settle(t.getTxnRef(), false);
        return view(topUps.findByTxnRef(txnRef).orElse(t));
    }

    // ==================== VNPay ====================

    /** The buyer comes back from VNPay (public: the signature proves it). */
    public Map<String, Object> handleReturn(Map<String, String> params) {
        if (!vnpay.signatureValid(params)) throw bad("Chữ ký không hợp lệ: kết quả thanh toán có thể đã bị sửa");
        String txnRef = params.get("vnp_TxnRef");
        WalletTopUp t = topUps.lockByTxnRef(txnRef).orElseThrow(() -> new ApiException("Không tìm thấy giao dịch nạp tiền", HttpStatus.NOT_FOUND));
        String code = params.getOrDefault("vnp_ResponseCode", "99");
        boolean success = "00".equals(code) && "00".equals(params.getOrDefault("vnp_TransactionStatus", "00"));
        // the IPN is the authority, but VNPay can't reach a server on localhost: the signed return confirms too
        if (success && amountMatches(t, params)) confirm(t, params);
        else if (!success) fail(t, VnpayService.responseMessage(code));
        Map<String, Object> r = view(t);
        r.put("kind", "TOP_UP");
        r.put("code", code);
        r.put("success", t.getStatus() == WalletTopUp.Status.PAID);
        r.put("message", t.getStatus() == WalletTopUp.Status.PAID ? "Nạp tiền thành công" : VnpayService.responseMessage(code));
        return r;
    }

    /** VNPay's server-to-server confirmation, in VNPay's answer format. */
    public Map<String, String> handleIpn(Map<String, String> params) {
        try {
            if (!vnpay.signatureValid(params)) return ipn("97", "Invalid Checksum");
            Optional<WalletTopUp> found = topUps.lockByTxnRef(params.get("vnp_TxnRef"));
            if (found.isEmpty()) return ipn("01", "Order not Found");
            WalletTopUp t = found.get();
            if (!amountMatches(t, params)) return ipn("04", "Invalid amount");
            if (t.getStatus() == WalletTopUp.Status.PAID) return ipn("02", "Order already confirmed");
            if ("00".equals(params.get("vnp_ResponseCode")) && "00".equals(params.get("vnp_TransactionStatus"))) confirm(t, params);
            else fail(t, VnpayService.responseMessage(params.get("vnp_ResponseCode")));
            return ipn("00", "Confirm Success");
        } catch (Exception e) {
            log.warn("VNPay IPN (top-up) failed: {}", e.getMessage());
            return ipn("99", "Unknow error");
        }
    }

    // top-ups left open: ask VNPay, credit the paid ones, close the others
    @Scheduled(fixedDelay = 5 * 60 * 1000L, initialDelay = 60 * 1000L)
    public void expireStale() {
        for (WalletTopUp t : topUps.findTop50ByStatusAndCreatedAtBeforeOrderByIdAsc(WalletTopUp.Status.PENDING,
                LocalDateTime.now().minusMinutes(EXPIRE_AFTER_MINUTES))) {
            try {
                settle(t.getTxnRef(), true);
            } catch (Exception e) {
                log.warn("Top-up {} not settled: {}", t.getTxnRef(), e.getMessage());
            }
        }
    }

    /** querydr: paid at VNPay -> confirm; otherwise expire (when `close`). */
    void settle(String txnRef, boolean close) {
        WalletTopUp t = topUps.lockByTxnRef(txnRef).orElse(null);
        if (t == null || t.getStatus() != WalletTopUp.Status.PENDING) return;
        JsonNode r = vnpay.queryTransaction(t.getTxnRef(), t.getCreatedAt(), "Kiem tra nap tien " + t.getTxnRef());
        if (r != null && "00".equals(r.path("vnp_TransactionStatus").asText()) && r.path("vnp_Amount").asText().equals(cents(t.getAmount()))) {
            Map<String, String> params = new HashMap<>();
            params.put("vnp_TransactionNo", r.path("vnp_TransactionNo").asText(null));
            params.put("vnp_PayDate", r.path("vnp_PayDate").asText(null));
            params.put("vnp_BankCode", r.path("vnp_BankCode").asText(null));
            confirm(t, params);
        } else if (close) {
            t.setStatus(WalletTopUp.Status.EXPIRED);
            if (t.getGatewayMessage() == null) t.setGatewayMessage("Hết thời gian thanh toán");
        }
    }

    // the row is locked by the caller: PAID is set and the wallet credited exactly once
    private void confirm(WalletTopUp t, Map<String, String> params) {
        if (t.getStatus() == WalletTopUp.Status.PAID) return;
        // a late success after FAILED / EXPIRED still credits: the money really arrived
        t.setStatus(WalletTopUp.Status.PAID);
        t.setPaidAt(LocalDateTime.now());
        t.setGatewayTransactionNo(params.get("vnp_TransactionNo"));
        t.setGatewayBankCode(params.get("vnp_BankCode"));
        t.setGatewayPayDate(params.get("vnp_PayDate"));
        t.setGatewayMessage(null);
        wallets.credit(t.getUserId(), t.getAmount());
        String bank = params.get("vnp_BankCode");
        transactions.save(ShoppiPayTransaction.builder().userId(t.getUserId()).type(ShoppiPayTransaction.Type.TOP_UP).amount(t.getAmount())
                .ref(t.getTxnRef()).note("Nạp tiền qua VNPay" + (bank != null && !bank.isBlank() ? " (" + bank + ")" : "")).build());
    }

    private static void fail(WalletTopUp t, String message) {
        if (t.getStatus() != WalletTopUp.Status.PENDING) return;
        t.setStatus(WalletTopUp.Status.FAILED);
        t.setGatewayMessage(message.length() > 160 ? message.substring(0, 160) : message);
    }

    private Map<String, Object> view(WalletTopUp t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("txnRef", t.getTxnRef());
        m.put("amount", t.getAmount());
        m.put("status", t.getStatus().name());
        m.put("message", t.getGatewayMessage());
        m.put("bankCode", t.getGatewayBankCode());
        m.put("transactionNo", t.getGatewayTransactionNo());
        m.put("createdAt", t.getCreatedAt());
        m.put("paidAt", t.getPaidAt());
        return m;
    }

    private static boolean amountMatches(WalletTopUp t, Map<String, String> params) {
        return cents(t.getAmount()).equals(params.get("vnp_Amount"));
    }

    private static String cents(BigDecimal amount) {
        return amount.multiply(BigDecimal.valueOf(100)).toBigInteger().toString();
    }

    private static Map<String, String> ipn(String code, String message) {
        return Map.of("RspCode", code, "Message", message);
    }

    private static ApiException bad(String m) {
        return new ApiException(m, HttpStatus.BAD_REQUEST);
    }
}
