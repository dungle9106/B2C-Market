package com.marketplace.backend.service;

import com.marketplace.backend.entity.Order;
import com.marketplace.backend.entity.OrderStatus;
import com.marketplace.backend.service.forecast.RevenueForecastTestAccess;
import com.marketplace.backend.service.risk.RetentionOfferTestAccess;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Đợt AI-2: personalised win-back offers, order-aware chat replies, revenue forecast with a baseline gate. */
class AiSecondWaveTest {

    @Test
    void offerGrowsWithRiskAndValueAndFollowsTheBasket() {
        int[] small = RetentionOfferTestAccess.offer(0.65, 300_000, 3);      // 100k per order
        int[] risky = RetentionOfferTestAccess.offer(0.9, 300_000, 3);
        int[] vip = RetentionOfferTestAccess.offer(0.9, 3_000_000, 6);       // 500k per order
        assertEquals(15, small[0]);
        assertEquals(20, risky[0]);
        assertEquals(25, vip[0]);                                            // + 5 for a valuable buyer
        assertEquals(30_000, small[1]);                                      // 30% of the basket, round
        assertEquals(100_000, vip[1]);                                       // capped
        assertEquals(300_000, vip[2]);                                       // minimum order ~60% of the basket
        assertEquals(0, RetentionOfferTestAccess.offer(0.7, 120_000, 2)[2]);  // small baskets: no minimum
    }

    @Test
    void chatReplyAnswersWhereTheOrderIs() {
        Order o = new Order();
        o.setCode("ORD-1");
        o.setStatus(OrderStatus.SHIPPING);
        o.setTrackingNumber("GHN123");
        o.setCarrier("GHN");
        o.setEstimatedDeliveryFrom(LocalDate.of(2026, 12, 11));
        o.setEstimatedDeliveryTo(LocalDate.of(2026, 12, 13));
        String a = ReplySuggestService.orderAnswer(o, " don cua em bao gio giao ");
        assertTrue(a.contains("ORD-1") && a.contains("đang được giao") && a.contains("GHN123") && a.contains("11/12 - 13/12"), a);

        o.setStatus(OrderStatus.PENDING);
        assertTrue(ReplySuggestService.orderAnswer(o, " huy don giup em ").contains("Hủy đơn"));
    }

    @Test
    void revenueForecastFallsBackToTheAverageWhenTheModelLoses() {
        // steady sales with a weekly pattern, then a sudden jump the model cannot have seen
        double[] sales = new double[120];
        for (int i = 0; i < sales.length; i++) sales[i] = (i % 7 >= 5 ? 1_300_000 : 900_000) + (i > 95 ? 400_000 : 0);
        Map<String, Object> f = RevenueForecastTestAccess.forecast(sales, LocalDate.of(2026, 8, 3), LocalDate.of(2026, 12, 1));
        assertEquals(true, f.get("enough"));
        assertNotNull(f.get("backtest"));
        assertTrue(((Number) f.get("next30")).longValue() > 0);
        assertEquals(30, ((java.util.List<?>) f.get("forecast")).size());
        @SuppressWarnings("unchecked") Map<String, Object> bt = (Map<String, Object>) f.get("backtest");
        boolean modelLost = ((Number) bt.get("wape")).doubleValue() > ((Number) bt.get("baselineWape")).doubleValue();
        assertEquals(modelLost, f.get("usedBaseline"));
    }

    @Test
    void tooLittleHistoryIsSaidPlainly() {
        Map<String, Object> f = RevenueForecastTestAccess.forecast(new double[]{0, 0, 100_000, 50_000}, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 5));
        assertEquals(false, f.get("enough"));
    }
}
