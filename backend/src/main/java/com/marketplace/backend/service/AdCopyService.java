package com.marketplace.backend.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketplace.backend.entity.Product;
import com.marketplace.backend.exception.ApiException;
import com.marketplace.backend.repository.ProductRepository;
import com.marketplace.backend.security.CurrentUser;
import com.marketplace.backend.service.spec.SpecCatalog;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * "Viết nội dung quảng cáo" for a seller's product, built only from facts the shop has (price, discount, rating,
 * sold count, free shipping, wholesale tiers, specifications, what reviews praise), never invented:
 *   SOCIAL  a post for Facebook / Zalo / TikTok with hashtags
 *   SHORT   a title of at most 60 characters (Flash Sale, ads, banners)
 *   CHAT    a message to the shop's followers / a greeting in chat
 * An LLM writes them when one is configured; otherwise templates fill in the facts. Always 3 variants.
 */
@Service
@RequiredArgsConstructor
public class AdCopyService {

    public static final List<String> CHANNELS = List.of("SOCIAL", "SHORT", "CHAT");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ProductRepository products;
    private final ReviewInsightService reviewInsights;
    private final AIService aiService;

    /** Facts of a product for its ads. */
    record Facts(String name, String shortName, BigDecimal price, BigDecimal original, int discount, double rating, int ratings,
                 int sold, boolean freeShip, boolean flashSale, String wholesale, String specs, List<String> pros, String shop) {}

    @Transactional(readOnly = true)
    public Map<String, Object> generate(Long productId, String channel) {
        String ch = channel == null ? "SOCIAL" : channel.trim().toUpperCase(Locale.ROOT);
        if (!CHANNELS.contains(ch)) throw new ApiException("Kênh không hợp lệ", HttpStatus.BAD_REQUEST);
        Product p = products.findById(productId)
                .filter(x -> x.getShop() != null && x.getShop().getSeller() != null && x.getShop().getSeller().getId().equals(CurrentUser.id()))
                .orElseThrow(() -> new ApiException("Không tìm thấy sản phẩm", HttpStatus.NOT_FOUND));
        Facts f = facts(p, pros(productId));

        List<Map<String, String>> variants = ai(f, ch);
        String source = "ai";
        if (variants.isEmpty()) {
            variants = rules(f, ch);
            source = "rule";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", ch);
        out.put("variants", variants);
        out.put("source", source);
        out.put("facts", describe(f));
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<String> pros(Long productId) {
        try {
            Object list = reviewInsights.highlights(productId, false).get("pros");
            if (!(list instanceof List<?> l)) return List.of();
            return l.stream().map(x -> (String) ((Map<String, Object>) x).get("label")).filter(Objects::nonNull).limit(3).toList();
        } catch (Exception e) {
            return List.of();
        }
    }

    static Facts facts(Product p, List<String> pros) {
        BigDecimal price = p.getEffectivePrice();
        BigDecimal original = p.getDisplayOriginalPrice();
        int discount = original == null || original.signum() == 0 ? 0
                : original.subtract(price).multiply(BigDecimal.valueOf(100)).divide(original, 0, RoundingMode.HALF_UP).intValue();
        String wholesale = p.getWholesaleTiers() == null || p.getWholesaleTiers().isEmpty() ? null
                : "mua từ " + p.getWholesaleTiers().get(0).getMinQty() + " chỉ " + NotificationService.vnd(p.getWholesaleTiers().get(0).getPrice()) + "/sp";
        return new Facts(p.getName(), shortName(p.getName()), price, original, Math.max(discount, 0),
                p.getRatingAvg() == null ? 0 : p.getRatingAvg(), p.getRatingCount() == null ? 0 : p.getRatingCount(),
                p.getSoldCount() == null ? 0 : p.getSoldCount(), p.isFreeShipping(), p.isFlashSaleActive(), wholesale,
                SpecCatalog.summary(p.getSpecs(), 3), pros, p.getShop().getName());
    }

    // "Điện thoại Samsung Galaxy S10" -> the first 6 words, enough for a title
    static String shortName(String name) {
        String[] w = name.trim().split("\\s+");
        return w.length <= 6 ? name.trim() : String.join(" ", Arrays.copyOf(w, 6));
    }

    static String describe(Facts f) {
        List<String> parts = new ArrayList<>();
        parts.add("Sản phẩm: " + f.name());
        parts.add("Giá: " + NotificationService.vnd(f.price()) + (f.discount() > 0 ? " (giảm " + f.discount() + "% từ " + NotificationService.vnd(f.original()) + ")" : ""));
        if (f.ratings() > 0) parts.add("Đánh giá: " + String.format(Locale.ROOT, "%.1f", f.rating()) + "/5 từ " + f.ratings() + " lượt");
        if (f.sold() > 0) parts.add("Đã bán: " + f.sold());
        if (f.freeShip()) parts.add("Miễn phí vận chuyển");
        if (f.flashSale()) parts.add("Đang Flash Sale");
        if (f.wholesale() != null) parts.add("Giá sỉ: " + f.wholesale());
        if (!f.specs().isBlank()) parts.add("Thông số: " + f.specs());
        if (!f.pros().isEmpty()) parts.add("Khách khen: " + String.join(", ", f.pros()));
        parts.add("Shop: " + f.shop());
        return String.join("\n", parts);
    }

    private List<Map<String, String>> ai(Facts f, String ch) {
        String task = switch (ch) {
            case "SHORT" -> "3 tiêu đề quảng cáo ngắn (tối đa 60 ký tự mỗi tiêu đề) cho Flash Sale / banner. body để trống.";
            case "CHAT" -> "3 tin nhắn ngắn (2-3 câu, thân thiện) shop gửi người theo dõi để giới thiệu sản phẩm. title là lời chào ngắn.";
            default -> "3 bài đăng mạng xã hội (Facebook/Zalo/TikTok) 3-5 câu, có emoji vừa phải và 3-5 hashtag tiếng Việt ở cuối. title là câu mở đầu thu hút.";
        };
        String answer = aiService.completeOrNull(
                "Bạn là người viết quảng cáo cho shop trên sàn thương mại điện tử Việt Nam. Viết tiếng Việt tự nhiên, hấp dẫn nhưng trung thực: "
                        + "CHỈ dùng các sự thật được cho (giá, giảm giá, đánh giá, thông số...), không bịa khuyến mãi, quà tặng hay số liệu. "
                        + "Trả về JSON dạng [{\"title\": \"...\", \"body\": \"...\"}], không giải thích. Yêu cầu: " + task,
                describe(f));
        if (answer == null) return List.of();
        int a = answer.indexOf('['), b = answer.lastIndexOf(']');
        if (a < 0 || b <= a) return List.of();
        try {
            List<Map<String, Object>> raw = JSON.readValue(answer.substring(a, b + 1), new TypeReference<>() {});
            List<Map<String, String>> out = new ArrayList<>();
            for (Map<String, Object> m : raw) {
                String title = Objects.toString(m.get("title"), "").trim();
                String body = Objects.toString(m.get("body"), "").trim();
                if (title.isEmpty() && body.isEmpty()) continue;
                if (ch.equals("SHORT") && title.length() > 60) title = title.substring(0, 60).trim();
                out.add(Map.of("title", title, "body", body));
                if (out.size() == 3) break;
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    /** Templates over the facts: what is said depends on what the product really has. */
    static List<Map<String, String>> rules(Facts f, String ch) {
        String price = NotificationService.vnd(f.price());
        String deal = f.discount() >= 5 ? "giảm " + f.discount() + "%" : null;
        String proof = f.ratings() >= 3 && f.rating() >= 4 ? "⭐ " + String.format(Locale.ROOT, "%.1f", f.rating()) + "/5 từ " + f.ratings() + " đánh giá"
                : f.sold() >= 10 ? "đã bán " + f.sold() + "+" : null;
        String ship = f.freeShip() ? "miễn phí vận chuyển" : null;
        String praise = f.pros().isEmpty() ? null : "khách khen " + String.join(", ", f.pros()).toLowerCase(Locale.ROOT);
        String specs = f.specs().isBlank() ? null : f.specs();
        String tag = "#" + f.shortName().replaceAll("[^\\p{L}\\p{N}]+", "");
        List<Map<String, String>> out = new ArrayList<>();
        switch (ch) {
            case "SHORT" -> {
                out.add(v(cut((deal != null ? capital(deal) + " " : "Chỉ " + price + " – ") + f.shortName(), 60), ""));
                out.add(v(cut(f.shortName() + " chỉ " + price + (ship != null ? " · Freeship" : ""), 60), ""));
                out.add(v(cut((f.flashSale() ? "⚡ Flash Sale: " : "🔥 Hot: ") + f.shortName() + (proof != null && proof.startsWith("⭐") ? " ⭐" + String.format(Locale.ROOT, "%.1f", f.rating()) : ""), 60), ""));
            }
            case "CHAT" -> {
                out.add(v("Chào bạn 👋", join("Shop " + f.shop() + " gửi bạn " + f.name() + " giá chỉ " + price + (deal != null ? " (" + deal + ")" : "") + ".",
                        proof != null ? capital(proof) + "." : null, "Bạn cần tư vấn thêm cứ nhắn shop nhé!")));
                out.add(v("Hàng mới về shop nè 💌", join(f.name() + " đang có sẵn, giá " + price + ".", specs != null ? specs + "." : null,
                        ship != null ? "Đơn này được " + ship + "." : null)));
                out.add(v("Ưu đãi cho bạn 🎁", join(deal != null ? capital(deal) + " cho " + f.name() + ", chỉ còn " + price + "." : f.name() + " giá tốt " + price + ".",
                        f.wholesale() != null ? "Mua nhiều còn rẻ hơn: " + f.wholesale() + "." : null, "Số lượng có hạn, đặt sớm bạn nhé!")));
            }
            default -> {
                out.add(v("🔥 " + f.shortName() + " – chỉ " + price, join(
                        f.name() + (deal != null ? " đang " + deal + ", còn " + price : " giá " + price) + " tại " + f.shop() + ".",
                        specs != null ? "✅ " + specs : null, proof != null ? "✅ " + capital(proof) : null, ship != null ? "🚚 " + capital(ship) : null,
                        "👉 Đặt ngay trên Shoppi!", tag + " #Shoppi #SanDeal")));
                out.add(v("Bạn đang tìm " + f.shortName().toLowerCase(Locale.ROOT) + "?", join(
                        praise != null ? capital(praise) + "." : "Sản phẩm đang được nhiều bạn quan tâm.",
                        f.name() + " – " + price + (deal != null ? " (" + deal + ")" : "") + ".",
                        f.wholesale() != null ? "💡 Mua nhiều giá tốt: " + f.wholesale() + "." : null,
                        "Ghé " + f.shop() + " trên Shoppi nhé 💖", tag + " #Shoppi #MuaSamOnline")));
                out.add(v((f.flashSale() ? "⚡ FLASH SALE ⚡ " : "✨ ") + f.shortName(), join(
                        "Giá chỉ " + price + (f.original() != null && deal != null ? " (giá gốc " + NotificationService.vnd(f.original()) + ")" : "") + ".",
                        proof != null ? capital(proof) + "." : null, ship != null ? capital(ship) + " toàn quốc." : null,
                        "Số lượng có hạn!", tag + " #Shoppi #DealHot")));
            }
        }
        return out;
    }

    private static Map<String, String> v(String title, String body) {
        return Map.of("title", title, "body", body);
    }

    private static String join(String... parts) {
        return String.join("\n", Arrays.stream(parts).filter(s -> s != null && !s.isBlank()).toList());
    }

    private static String capital(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1).trim() + "…";
    }
}
