package com.marketplace.backend.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The template ads only say what the product really has. */
class AdCopyRulesTest {

    private static String all(List<Map<String, String>> v) {
        return v.stream().map(m -> m.get("title") + "\n" + m.get("body")).reduce("", String::concat).toLowerCase();
    }

    @Test
    void plainProductGetsNoInventedPromises() {
        var f = new AdCopyService.Facts("Áo thun nam cotton basic", "Áo thun nam cotton basic", new BigDecimal("150000"), null, 0,
                0, 0, 0, false, false, null, "", List.of(), "Shop A");
        for (String ch : AdCopyService.CHANNELS) {
            String text = all(AdCopyService.rules(f, ch));
            assertFalse(text.contains("giảm"), ch + ": " + text);
            assertFalse(text.contains("freeship") || text.contains("miễn phí vận chuyển"), ch + ": " + text);
            assertFalse(text.contains("flash sale") || text.contains("⭐"), ch + ": " + text);
            assertTrue(text.contains("150.000"), ch + ": " + text);
            assertEquals(3, AdCopyService.rules(f, ch).size());
        }
        AdCopyService.rules(f, "SHORT").forEach(v -> assertTrue(v.get("title").length() <= 60));
    }

    @Test
    void realFactsAreUsed() {
        var f = new AdCopyService.Facts("Điện thoại Google Pixel 6", "Điện thoại Google Pixel 6", new BigDecimal("12990000"), new BigDecimal("15990000"), 19,
                4.8, 25, 120, true, false, "mua từ 3 chỉ ₫12.500.000/sp", "RAM 8 GB", List.of("Pin trâu"), "Shop B");
        String text = all(AdCopyService.rules(f, "SOCIAL"));
        assertTrue(text.contains("giảm 19%"), text);
        assertTrue(text.contains("4.8/5"), text);
        assertTrue(text.contains("miễn phí vận chuyển"), text);
        assertTrue(text.contains("ram 8 gb"), text);
        assertTrue(text.contains("pin trâu"), text);
    }
}
