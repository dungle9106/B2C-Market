package com.marketplace.backend.service;

import com.marketplace.backend.dto.response.ProductResponse;
import com.marketplace.backend.exception.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * "So sánh sản phẩm": 2 to 4 products side by side (price, rating, sold, shipping, returns, shop) with what buyers
 * praise / complain about in each (ReviewInsightService, aspects found in the comments), the best one on each
 * criterion, and a short verdict written by the LLM when one is configured (otherwise from the numbers).
 * Also a tool of the shopping assistant (ShoppingAgent: compare_products).
 */
@Service
@RequiredArgsConstructor
public class ProductCompareService {

    public static final int MAX = 4;
    // fewer reviews than this: the average rating is not trusted for "best rated"
    static final int MIN_REVIEWS = 3;

    private final ProductService productService;
    private final ReviewInsightService reviewInsights;
    private final AIService aiService;

    public Map<String, Object> compare(List<Long> ids, boolean withAi) {
        List<Long> distinct = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().limit(MAX).toList();
        if (distinct.size() < 2) throw new ApiException("Chọn ít nhất 2 sản phẩm để so sánh", HttpStatus.BAD_REQUEST);

        List<Map<String, Object>> items = new ArrayList<>();
        for (Long id : distinct) {
            ProductResponse p = productService.getDetail(id, null);
            Map<String, Object> h = reviewInsights.highlights(id, false);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("name", p.getName());
            m.put("thumbnailUrl", p.getThumbnailUrl());
            m.put("price", p.getPrice());
            m.put("originalPrice", p.getOriginalPrice());
            m.put("discountPercent", p.getDiscountPercent());
            m.put("flashSale", p.isFlashSale());
            m.put("ratingAvg", p.getRatingAvg());
            m.put("ratingCount", p.getRatingCount());
            m.put("soldCount", p.getSoldCount());
            m.put("stock", p.getStock());
            m.put("freeShipping", p.isFreeShipping());
            m.put("returnDays", p.getReturnDays());
            m.put("preOrder", p.isPreOrder());
            m.put("preOrderDays", p.getPreOrderDays());
            m.put("wholesale", p.getWholesaleTiers() != null && !p.getWholesaleTiers().isEmpty());
            m.put("variants", p.getVariants() == null ? 0 : p.getVariants().size());
            m.put("categoryName", p.getCategoryName());
            m.put("shopId", p.getShopId());
            m.put("shopName", p.getShopName());
            m.put("shopRating", p.getShopRating());
            m.put("shopMall", p.isShopMall());
            m.put("province", p.getProvince());
            m.put("specs", p.getSpecs() == null ? Map.of() : p.getSpecs());
            m.put("pros", labels(h.get("pros")));
            m.put("cons", labels(h.get("cons")));
            items.add(m);
        }

        Map<String, Object> best = new LinkedHashMap<>();
        best.put("price", argBest(items, m -> (BigDecimal) m.get("price"), false));
        best.put("rating", argBest(items.stream().filter(m -> num(m.get("ratingCount")) >= MIN_REVIEWS).toList(),
                m -> BigDecimal.valueOf(((Number) Objects.requireNonNullElse(m.get("ratingAvg"), 0)).doubleValue()), true));
        best.put("sold", argBest(items, m -> BigDecimal.valueOf(num(m.get("soldCount"))), true));
        best.put("returnDays", argBest(items, m -> BigDecimal.valueOf(num(m.get("returnDays"))), true));

        String rule = ruleVerdict(items, best);
        String ai = withAi ? aiService.completeOrNull(
                "Bạn là trợ lý mua sắm. So sánh các sản phẩm dưới đây cho người mua bằng 3-4 câu tiếng Việt: điểm mạnh của từng sản phẩm, "
                        + "nên chọn sản phẩm nào theo nhu cầu (tiết kiệm, chất lượng, giao nhanh...). Chỉ dùng dữ liệu được cho, không bịa.",
                items.stream().map(ProductCompareService::describe).collect(Collectors.joining("\n"))) : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("products", items);
        out.put("specRows", specRows(items));
        out.put("best", best);
        out.put("sameCategory", items.stream().map(m -> m.get("categoryName")).distinct().count() == 1);
        out.put("verdict", ai != null ? ai : rule);
        out.put("source", ai != null ? "ai" : "rule");
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<String> labels(Object points) {
        if (!(points instanceof List<?> list)) return List.of();
        return list.stream().map(p -> (String) ((Map<String, Object>) p).get("label")).toList();
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }

    /** id of the item with the highest (or lowest) value; null when tied for everyone or no candidate. */
    static Long argBest(List<Map<String, Object>> items, Function<Map<String, Object>, BigDecimal> value, boolean highest) {
        if (items.isEmpty()) return null;
        Comparator<Map<String, Object>> cmp = Comparator.comparing(value);
        Map<String, Object> top = highest ? Collections.max(items, cmp) : Collections.min(items, cmp);
        BigDecimal v = value.apply(top);
        long tied = items.stream().filter(m -> value.apply(m).compareTo(v) == 0).count();
        return tied > 1 && tied == items.size() ? null : (Long) top.get("id");
    }

    static String ruleVerdict(List<Map<String, Object>> items, Map<String, Object> best) {
        Map<Object, String> name = new HashMap<>();
        items.forEach(m -> name.put(m.get("id"), shortName((String) m.get("name"))));
        List<String> parts = new ArrayList<>();
        if (best.get("price") != null) parts.add("Giá tốt nhất: " + name.get(best.get("price")));
        if (best.get("rating") != null) parts.add("đánh giá cao nhất: " + name.get(best.get("rating")));
        if (best.get("sold") != null) parts.add("bán chạy nhất: " + name.get(best.get("sold")));
        if (best.get("returnDays") != null) parts.add("đổi trả lâu nhất: " + name.get(best.get("returnDays")));
        if (parts.isEmpty()) return "Các sản phẩm tương đương nhau về giá, đánh giá và lượt bán.";
        return String.join("; ", parts) + ".";
    }

    /** One row per specification any of the products has: { key, label, values: [shown value or null per product], best } */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> specRows(List<Map<String, Object>> items) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (com.marketplace.backend.service.spec.SpecCatalog.Field f : com.marketplace.backend.service.spec.SpecCatalog.fields()) {
            List<String> values = new ArrayList<>();
            boolean any = false;
            Long best = null;
            BigDecimal top = null;
            for (Map<String, Object> m : items) {
                String v = ((Map<String, String>) m.getOrDefault("specs", Map.of())).get(f.key());
                values.add(v == null ? null : com.marketplace.backend.service.spec.SpecCatalog.format(f.key(), v));
                if (v == null) continue;
                any = true;
                // more is better for the numeric specs buyers compare (RAM, storage, battery, camera, screen)
                if (f.numeric() && !f.key().equals("pages") && !f.key().equals("power_w")) {
                    try {
                        BigDecimal n = new BigDecimal(v);
                        if (top == null || n.compareTo(top) > 0) { top = n; best = (Long) m.get("id"); }
                        else if (n.compareTo(top) == 0) best = null;
                    } catch (NumberFormatException ignored) { }
                }
            }
            if (!any) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", f.key());
            row.put("label", f.label());
            row.put("values", values);
            row.put("best", values.stream().filter(Objects::nonNull).count() >= 2 ? best : null);
            rows.add(row);
        }
        return rows;
    }

    private static String shortName(String s) {
        return s.length() <= 40 ? s : s.substring(0, 37) + "...";
    }

    @SuppressWarnings("unchecked")
    private static String describe(Map<String, Object> m) {
        return "- " + m.get("name") + ": giá " + m.get("price") + "đ, " + m.get("ratingAvg") + "★ (" + m.get("ratingCount") + " đánh giá), đã bán "
                + m.get("soldCount") + (Boolean.TRUE.equals(m.get("freeShipping")) ? ", freeship" : "") + ", đổi trả " + m.get("returnDays")
                + " ngày, shop " + m.get("shopName") + (m.get("shopRating") != null ? " (" + m.get("shopRating") + "★)" : "")
                + "; thông số: " + com.marketplace.backend.service.spec.SpecCatalog.summary((Map<String, String>) m.get("specs"), 8)
                + "; khách khen: " + m.get("pros") + "; khách chê: " + m.get("cons");
    }
}
