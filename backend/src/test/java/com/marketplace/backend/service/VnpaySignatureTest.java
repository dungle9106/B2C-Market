package com.marketplace.backend.service;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/** VNPay signatures (HMAC-SHA512 over the sorted, URL-encoded vnp_ parameters): what VNPay signs is accepted, a change is not. */
class VnpaySignatureTest {

    static final String SECRET = "TESTSECRETKEY1234567890ABCDEFGH";
    final VnpayService vnpay = new VnpayService(null, null, null, null, null, null, null, null);
    final VnpayService.Settings settings = new VnpayService.Settings(true, "SHOPPI01", SECRET, VnpayService.SANDBOX_PAY, VnpayService.SANDBOX_API);

    // what VNPay sends back: every vnp_ parameter, then the hash of them
    static Map<String, String> signed(Map<String, String> fields) {
        String hash = VnpayService.hmac(SECRET, VnpayService.encode(new TreeMap<>(fields)));
        Map<String, String> p = new HashMap<>(fields);
        p.put("vnp_SecureHash", hash.toUpperCase());   // VNPay may send it in upper case
        p.put("vnp_SecureHashType", "HmacSHA512");     // not part of the signed data
        return p;
    }

    static Map<String, String> sample() {
        Map<String, String> f = new HashMap<>();
        f.put("vnp_Amount", "10000000");
        f.put("vnp_BankCode", "NCB");
        f.put("vnp_OrderInfo", "Nap tien vi ShoppiPay NAP2612071430001234");
        f.put("vnp_PayDate", "20261207143055");
        f.put("vnp_ResponseCode", "00");
        f.put("vnp_TmnCode", "SHOPPI01");
        f.put("vnp_TransactionNo", "14123456");
        f.put("vnp_TransactionStatus", "00");
        f.put("vnp_TxnRef", "NAP2612071430001234");
        return f;
    }

    @Test
    void genuineAnswerIsAccepted() {
        assertThat(vnpay.verify(settings, signed(sample()))).isTrue();
    }

    @Test
    void changedAmountOrResultIsRejected() {
        Map<String, String> p = signed(sample());
        p.put("vnp_Amount", "1000000000");            // 100 000 đ turned into 10 000 000 đ
        assertThat(vnpay.verify(settings, p)).isFalse();
        Map<String, String> q = signed(sample());
        q.put("vnp_ResponseCode", "00");
        q.put("vnp_TransactionStatus", "02");
        assertThat(vnpay.verify(settings, q)).isFalse();
    }

    @Test
    void otherSecretOrMissingHashIsRejected() {
        Map<String, String> p = signed(sample());
        VnpayService.Settings other = new VnpayService.Settings(true, "SHOPPI01", "ANOTHERSECRET987654321", VnpayService.SANDBOX_PAY, VnpayService.SANDBOX_API);
        assertThat(vnpay.verify(other, p)).isFalse();
        p.remove("vnp_SecureHash");
        assertThat(vnpay.verify(settings, p)).isFalse();
    }

    @Test
    void topUpReferencesAreToldApartFromCheckouts() {
        assertThat(WalletTopUpService.isTopUp("NAP2612071430001234")).isTrue();
        assertThat(WalletTopUpService.isTopUp("CK261207143000123-45678")).isFalse();
        assertThat(WalletTopUpService.isTopUp(null)).isFalse();
    }
}
