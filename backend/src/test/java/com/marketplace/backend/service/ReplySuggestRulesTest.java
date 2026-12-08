package com.marketplace.backend.service;

import com.marketplace.backend.entity.Product;
import com.marketplace.backend.entity.ProductVariant;
import com.marketplace.backend.entity.Shop;
import com.marketplace.backend.repository.VoucherRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

// rule-based answers of the shop's chat assistant (used when no LLM is available)
class ReplySuggestRulesTest {

    private final ReplySuggestService replies = new ReplySuggestService(mock(AIService.class), mock(VoucherRepository.class));
    private final Shop shop = Shop.builder().id(1L).name("ZEZE").handlingDays(1).province("Hà Nội").build();

    private Product product(String name, String... variants) {
        Product p = Product.builder().id(1L).name(name).price(new BigDecimal("99000")).stock(50).variants(new ArrayList<>()).build();
        for (String v : variants) p.getVariants().add(ProductVariant.builder().name(v).stock(10).build());
        return p;
    }

    @Test
    void askingForTheOptionsOfAPhoneCaseDoesNotAskForHeightAndWeight() {
        String a = replies.rulesOrNull("Có những phân loại nào?", product("Ốp lưng silicon iPhone 12 màu mận"), shop, "An", null);
        assertNotNull(a);
        assertTrue(a.contains("chỉ có một loại"), a);
        assertFalse(a.contains("chiều cao"), a);

        String b = replies.rulesOrNull("có màu nào vậy shop", product("Ốp lưng iPhone 15", "Đen", "Trắng", "Hồng"), shop, "An", null);
        assertTrue(b.contains("Đen, Trắng, Hồng"), b);
        assertFalse(b.contains("chiều cao"), b);
    }

    @Test
    void aFitQuestionStillAsksForMeasurements() {
        String a = replies.rulesOrNull("cao 1m65 nặng 55kg mặc size nào vừa", product("Áo thun cotton", "S", "M", "L"), shop, "An", null);
        assertTrue(a.contains("S, M, L"), a);
        assertTrue(a.contains("chiều cao"), a);
    }

    @Test
    void noRuleMatchesMeansHandOver() {
        // a complaint goes to the seller even when a rule (returns) would match
        var a = replies.autoAnswer("shop ơi hàng của mình bị lỗi muốn khiếu nại", product("Ốp lưng"), shop, "An", null, java.util.List.of());
        assertTrue(a.handOff());
        assertFalse(replies.autoAnswer("Sản phẩm này còn hàng không shop?", product("Ốp lưng"), shop, "An", null, java.util.List.of()).handOff());
    }
}
