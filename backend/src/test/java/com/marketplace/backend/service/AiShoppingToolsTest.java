package com.marketplace.backend.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Đợt AI-1: SEO keywords from real searches, product comparison, buyer review summary. */
class AiShoppingToolsTest {

    private static SeoKeywordService.Keyword kw(String display, long searches) {
        return new SeoKeywordService.Keyword(SeoKeywordService.norm(display), display, searches);
    }

    @Test
    void seoKeepsOnlyKeywordsThatDescribeTheProductAsMatches() {
        List<SeoKeywordService.Keyword> all = List.of(kw("nước rửa chén", 42), kw("nước giặt", 60), kw("viên rửa chén", 4), kw("nước mắm", 30));
        String name = SeoKeywordService.norm("Nước rửa chén hương chanh 750ml");
        List<String> category = List.of(SeoKeywordService.norm("Viên rửa chén Finish"), SeoKeywordService.norm("Nước rửa chén Sunlight"));
        var ranked = SeoKeywordService.rank(all, name, name, category);

        assertEquals("nước rửa chén", ranked.get(0).kw().display());
        assertTrue(ranked.get(0).match());
        // same category, shares words: shown as related, never as a match
        assertTrue(ranked.stream().anyMatch(s -> s.kw().display().equals("viên rửa chén") && !s.match()));
        // popular but about another product: left out
        assertTrue(ranked.stream().noneMatch(s -> s.kw().display().equals("nước giặt") || s.kw().display().equals("nước mắm")));
    }

    @Test
    void seoMatchesWholeWordsWithoutAccents() {
        assertTrue(SeoKeywordService.contains("Áo thun nam", "ao thun"));
        assertFalse(SeoKeywordService.contains("Bao thung carton", "ao thun"));
    }

    private static Map<String, Object> item(long id, String name, long price, double rating, int reviews, int sold, int returnDays) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("price", BigDecimal.valueOf(price));
        m.put("ratingAvg", rating);
        m.put("ratingCount", reviews);
        m.put("soldCount", sold);
        m.put("returnDays", returnDays);
        return m;
    }

    @Test
    void compareFindsTheBestOnEachCriterion() {
        List<Map<String, Object>> items = List.of(item(1, "A", 100_000, 4.9, 2, 50, 7), item(2, "B", 120_000, 4.7, 30, 500, 7), item(3, "C", 90_000, 4.2, 10, 20, 7));
        assertEquals(3L, ProductCompareService.argBest(items, m -> (BigDecimal) m.get("price"), false));
        assertEquals(2L, ProductCompareService.argBest(items, m -> BigDecimal.valueOf((int) m.get("soldCount")), true));
        // everyone tied: no winner
        assertNull(ProductCompareService.argBest(items, m -> BigDecimal.valueOf((int) m.get("returnDays")), true));

        Map<String, Object> best = new HashMap<>();
        best.put("price", 3L);
        best.put("sold", 2L);
        String v = ProductCompareService.ruleVerdict(items, best);
        assertTrue(v.contains("Giá tốt nhất: C") && v.contains("bán chạy nhất: B"), v);
    }

    @Test
    void buyerReviewSummaryNamesPraiseAndComplaint() {
        Object[] good = {1L, 7L, "Kem", 5, "Chất lượng tốt, đóng gói cẩn thận", null, "X"};
        Object[] bad = {2L, 7L, "Kem", 3, "Giao hàng chậm quá", null, "Y"};
        ReviewInsightService.Analysis an = ReviewInsightService.analyze(List.<Object[]>of(good, bad));
        assertEquals(2, an.withComment);
        assertTrue(an.stats.get("QUALITY").positive > 0);
        assertTrue(an.stats.get("DELIVERY").negative > 0);

        String s = ReviewInsightService.buyerSummary(2, 4.0,
                List.of(Map.of("label", "Chất lượng & chất liệu")), List.of(Map.of("label", "Giao hàng", "negative", 1)));
        assertTrue(s.contains("chất lượng") && s.contains("giao hàng (1 lượt chê)"), s);
    }

    @Test
    void scratchedBoxIsAComplaint() {
        Object[] r = {1L, 7L, "Kem", 4, "hộp bị trầy nhẹ", null, "X"};
        assertEquals(1, ReviewInsightService.analyze(List.<Object[]>of(r)).stats.get("PACKAGING").negative);
    }
}
