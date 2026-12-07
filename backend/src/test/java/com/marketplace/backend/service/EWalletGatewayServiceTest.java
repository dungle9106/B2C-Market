package com.marketplace.backend.service;

import com.marketplace.backend.entity.*;
import com.marketplace.backend.repository.OrderRepository;
import com.marketplace.backend.repository.PlatformSettingRepository;
import com.marketplace.backend.security.SecretCipher;
import com.marketplace.backend.security.SocialLoginSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** MoMo / ZaloPay callbacks: only a correctly signed confirmation, for the right amount, marks a checkout paid. */
class EWalletGatewayServiceTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final PlatformSettingRepository settings = mock(PlatformSettingRepository.class);
    private final TrackingService tracking = mock(TrackingService.class);
    private EWalletGatewayService gw;
    private Order order;

    @BeforeEach
    void setUp() {
        when(settings.findById(anyString())).thenReturn(Optional.empty());
        gw = new EWalletGatewayService(orders, settings, mock(SecretCipher.class), tracking, mock(PlatformConfig.class),
                mock(AdminAuditService.class), mock(WebClient.class), mock(SocialLoginSettings.class));
        ReflectionTestUtils.setField(gw, "envMomoPartner", "MOMOTEST");
        ReflectionTestUtils.setField(gw, "envMomoAccess", "access123");
        ReflectionTestUtils.setField(gw, "envMomoSecret", "momo-secret-key");
        ReflectionTestUtils.setField(gw, "envZaloApp", "1234");
        ReflectionTestUtils.setField(gw, "envZaloKey1", "zalo-key-one");
        ReflectionTestUtils.setField(gw, "envZaloKey2", "zalo-key-two");

        order = Order.builder().id(1L).code("ORD-1").checkoutCode("CK1").status(OrderStatus.AWAITING_PAYMENT)
                .total(BigDecimal.valueOf(150_000)).createdAt(LocalDateTime.now()).build();
        order.setPayment(Payment.builder().order(order).method(PaymentMethod.E_WALLET).status(PaymentStatus.PENDING).build());
        when(orders.findByCheckoutCode("CK1")).thenReturn(List.of(order));
    }

    @Test
    void hmacSha256() {
        assertEquals("f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8",
                EWalletGatewayService.hmac("key", "The quick brown fox jumps over the lazy dog"));
    }

    @Test
    void referencesLeadBackToTheCheckout() {
        assertEquals("CK261207232621532", EWalletGatewayService.checkoutOf("MOMO", "CK261207232621532-48213"));
        assertEquals("CK261207232621532", EWalletGatewayService.checkoutOf("ZALOPAY", "261207_CK261207232621532-48213"));
        assertNull(EWalletGatewayService.checkoutOf("MOMO", "garbage"));
    }

    @Test
    void bothWalletsAreAvailableWithTheirKeys() {
        assertTrue(gw.available("MOMO"));
        assertTrue(gw.available("ZALOPAY"));
        assertFalse(gw.available("VNPAY"));
        ReflectionTestUtils.setField(gw, "envZaloKey2", "");
        assertFalse(gw.available("ZALOPAY"));
    }

    @Test
    void zaloPayCallbackSignedWithKey2ConfirmsThePayment() {
        String ref = "261207_CK1-111";
        order.getPayment().setGatewayTxnRef(ref);
        String data = "{\"app_trans_id\":\"" + ref + "\",\"amount\":150000,\"zp_trans_id\":987654}";

        Map<String, Object> forged = gw.zaloCallback(Map.of("data", data, "mac", EWalletGatewayService.hmac("wrong", data), "type", 1));
        assertEquals(-1, forged.get("return_code"));
        assertEquals(OrderStatus.AWAITING_PAYMENT, order.getStatus());

        Map<String, Object> ok = gw.zaloCallback(Map.of("data", data, "mac", EWalletGatewayService.hmac("zalo-key-two", data), "type", 1));
        assertEquals(1, ok.get("return_code"));
        assertEquals(OrderStatus.PENDING, order.getStatus());
        assertEquals(PaymentStatus.PAID, order.getPayment().getStatus());
        assertEquals("987654", order.getPayment().getGatewayTransactionNo());
        verify(tracking).add(eq(order), eq("PAID"), contains("ZaloPay"), isNull());
    }

    @Test
    void zaloPayCallbackForAnotherAmountIsIgnored() {
        String ref = "261207_CK1-111";
        order.getPayment().setGatewayTxnRef(ref);
        String data = "{\"app_trans_id\":\"" + ref + "\",\"amount\":1000,\"zp_trans_id\":1}";
        gw.zaloCallback(Map.of("data", data, "mac", EWalletGatewayService.hmac("zalo-key-two", data)));
        assertEquals(OrderStatus.AWAITING_PAYMENT, order.getStatus());
    }

    @Test
    void momoIpnNeedsMomosSignature() {
        String ref = "CK1-222";
        order.getPayment().setGatewayTxnRef(ref);
        Map<String, Object> ipn = new LinkedHashMap<>(Map.of("partnerCode", "MOMOTEST", "orderId", ref, "requestId", ref,
                "amount", 150000, "orderInfo", "Thanh toán đơn hàng CK1", "orderType", "momo_wallet", "transId", 4455667788L,
                "resultCode", 0, "message", "Thành công.", "payType", "qr"));
        ipn.put("responseTime", 1765100000000L);
        ipn.put("extraData", "");
        String raw = "accessKey=access123&amount=150000&extraData=&message=Thành công.&orderId=" + ref
                + "&orderInfo=Thanh toán đơn hàng CK1&orderType=momo_wallet&partnerCode=MOMOTEST&payType=qr&requestId=" + ref
                + "&responseTime=1765100000000&resultCode=0&transId=4455667788";

        ipn.put("signature", EWalletGatewayService.hmac("not-the-secret", raw));
        gw.momoIpn(ipn);
        assertEquals(OrderStatus.AWAITING_PAYMENT, order.getStatus());

        ipn.put("signature", EWalletGatewayService.hmac("momo-secret-key", raw));
        gw.momoIpn(ipn);
        assertEquals(OrderStatus.PENDING, order.getStatus());
        assertEquals("4455667788", order.getPayment().getTransactionId());
    }
}
