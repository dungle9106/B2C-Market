package com.marketplace.backend.service;

import com.marketplace.backend.entity.CartItem;
import com.marketplace.backend.entity.Product;
import com.marketplace.backend.entity.ProductVariant;
import com.marketplace.backend.entity.Shop;
import com.marketplace.backend.entity.WholesaleTier;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** "Mua nhiều giảm giá" prices, "Hàng đặt trước" packing time, "Mời bạn bè" name masking. */
class WholesaleAndReferralTest {

    private static BigDecimal vnd(long v) {
        return BigDecimal.valueOf(v);
    }

    private static Product product() {
        Product p = Product.builder().id(1L).name("Nước giặt 3.8kg").price(vnd(200_000)).build();
        p.getWholesaleTiers().add(new WholesaleTier(5, vnd(185_000)));
        p.getWholesaleTiers().add(new WholesaleTier(10, vnd(170_000)));
        return p;
    }

    @Test
    void theHighestTierReachedSetsTheUnitPrice() {
        Product p = product();
        assertEquals(vnd(200_000), p.unitPriceFor(null, 4));
        assertEquals(vnd(185_000), p.unitPriceFor(null, 5));
        assertEquals(vnd(185_000), p.unitPriceFor(null, 9));
        assertEquals(vnd(170_000), p.unitPriceFor(null, 30));
        assertEquals(10, p.nextWholesaleTier(6).getMinQty(), "mua thêm 4 để được 170.000đ");
        assertNull(p.nextWholesaleTier(10));
    }

    @Test
    void aVariantKeepsItsExtraPrice() {
        ProductVariant big = ProductVariant.builder().id(7L).name("5kg").extraPrice(vnd(50_000)).stock(10).build();
        assertEquals(vnd(235_000), product().unitPriceFor(big, 5));
    }

    @Test
    void aRunningFlashSaleWinsOverTheTiers() {
        Product p = product();
        p.setFlashSalePrice(vnd(160_000));
        p.setFlashSaleStart(LocalDateTime.now().minusHours(1));
        p.setFlashSaleEnd(LocalDateTime.now().plusHours(1));
        assertEquals(vnd(160_000), p.unitPriceFor(null, 10));
        assertNull(p.nextWholesaleTier(1), "no 'buy more' hint during a flash sale");
    }

    @Test
    void allVariantsOfAProductCountTogether() {
        Product p = product();
        ProductVariant a = ProductVariant.builder().id(1L).name("Hương chanh").stock(9).build();
        ProductVariant b = ProductVariant.builder().id(2L).name("Hương lavender").stock(9).build();
        List<CartItem> items = List.of(CartItem.builder().id(1L).product(p).variant(a).quantity(3).build(),
                CartItem.builder().id(2L).product(p).variant(b).quantity(2).build());
        Map<Long, Integer> q = CartService.quantities(items);
        assertEquals(5, q.get(1L));
        assertEquals(vnd(185_000), p.unitPriceFor(a, q.get(1L)), "3 + 2 = 5 units: the 5+ tier");
    }

    @Test
    void aPreOrderProductPushesThePackingTime() {
        Shop shop = Shop.builder().handlingDays(2).build();
        Product normal = Product.builder().id(1L).build();
        Product pre = Product.builder().id(2L).preOrder(true).preOrderDays(14).build();
        assertEquals(2, CheckoutService.handlingDays(shop, List.of(CartItem.builder().product(normal).quantity(1).build())));
        assertEquals(14, CheckoutService.handlingDays(shop, List.of(CartItem.builder().product(normal).quantity(1).build(),
                CartItem.builder().product(pre).quantity(1).build())));
    }

    @Test
    void invitedFriendsAreShownWithAMaskedName() {
        assertEquals("Nguyễn M*** A**", ReferralService.mask("Nguyễn Minh Anh"));
        assertEquals("Lan", ReferralService.mask("Lan"));
        assertEquals("Người dùng Shoppi", ReferralService.mask(" "));
    }
}
