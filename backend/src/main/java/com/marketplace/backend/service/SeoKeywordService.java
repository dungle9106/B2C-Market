package com.marketplace.backend.service;

import com.marketplace.backend.repository.SearchKeywordDailyRepository;
import com.marketplace.backend.util.TextNormalizer;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

/**
 * "Từ khóa SEO" for the seller's product form, from what buyers really typed in the search box
 * (search_keyword_daily, last DAYS days) rather than words made up by a language model:
 *  - a keyword is relevant when its words are in the product name, or when it finds products of the same category;
 *  - ranked by searches x relevance;
 *  - the popular ones missing from the name / description are pointed out.
 * The LLM is only asked for ideas when the search data has too little for this product (marked source "ai").
 */
@Service
@RequiredArgsConstructor
public class SeoKeywordService {

    static final int DAYS = 90;
    static final int LIMIT = 12;
    private static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    private final SearchKeywordDailyRepository keywordRepository;
    private final JdbcTemplate jdbc;
    private final AIService aiService;

    record Keyword(String key, String display, long searches) { }

    public Map<String, Object> suggest(String name, Long categoryId, String description) {
        String n = norm(name);
        String d = norm(description);
        List<Keyword> all = keywordRepository.top(LocalDate.now(VIETNAM).minusDays(DAYS), 5000).stream()
                .map(r -> new Keyword((String) r[0], (String) r[1], ((Number) r[2]).longValue())).toList();
        Long cat = categoryId != null ? categoryId : guessCategory(n);
        List<String> categoryTexts = cat == null ? List.of()
                : jdbc.queryForList("SELECT search_text FROM products WHERE category_id = ? AND active = true AND search_text IS NOT NULL",
                String.class, cat);

        List<Map<String, Object>> out = rank(all, n + " " + d, n, categoryTexts).stream().limit(LIMIT).map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("keyword", s.kw().display());
            m.put("searches", s.kw().searches());
            m.put("inName", tokens(n).containsAll(tokens(s.kw().key())));   // the buyer's words are all in the name, in any order
            m.put("inDescription", contains(d, s.kw().key()));
            m.put("group", s.match() ? "match" : "related");
            m.put("source", "search");
            return m;
        }).collect(Collectors.toCollection(ArrayList::new));

        String source = "search";
        if (out.stream().filter(m -> "match".equals(m.get("group"))).count() < 3 && name != null && !name.isBlank()) {
            String ai = aiService.completeOrNull(
                    "Bạn là chuyên gia SEO cho sàn thương mại điện tử Việt Nam. Liệt kê 8 cụm từ khóa ngắn (2-4 từ) người mua hay gõ để tìm sản phẩm này, "
                            + "tiếng Việt có dấu, viết thường, cách nhau bằng dấu phẩy, không giải thích.",
                    "Tên sản phẩm: " + name + (description != null && !description.isBlank() ? "\nMô tả: " + description.substring(0, Math.min(500, description.length())) : ""));
            if (ai != null) {
                Set<String> have = out.stream().map(m -> norm((String) m.get("keyword"))).collect(Collectors.toSet());
                for (String k : ai.split("[,\\n]")) {
                    String kw = k.replaceAll("^[\\s\\-*•\\d.]+", "").trim().toLowerCase(Locale.ROOT);
                    if (kw.length() < 2 || kw.length() > 50 || !have.add(norm(kw)) || out.size() >= LIMIT) continue;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("keyword", kw);
                    m.put("searches", null);
                    m.put("inName", contains(n, norm(kw)));
                    m.put("inDescription", contains(d, norm(kw)));
                    m.put("group", "match");
                    m.put("source", "ai");
                    out.add(m);
                }
                source = "mixed";
            }
        }

        List<String> tips = new ArrayList<>();
        // only keywords that describe this product: never push a related product's words into the name
        List<Map<String, Object>> match = out.stream().filter(m -> "match".equals(m.get("group")) && "search".equals(m.get("source"))).toList();
        match.stream().filter(m -> !(Boolean) m.get("inName")).limit(2)
                .forEach(m -> tips.add("Đưa cụm “" + m.get("keyword") + "” vào tên sản phẩm (" + m.get("searches") + " lượt tìm trong " + DAYS + " ngày)"));
        match.stream().filter(m -> !(Boolean) m.get("inDescription")).limit(2)
                .forEach(m -> tips.add("Nhắc “" + m.get("keyword") + "” trong mô tả để dễ được tìm thấy hơn"));
        int len = name == null ? 0 : name.trim().length();
        if (len > 0 && len < 25) tips.add("Tên sản phẩm hơi ngắn (" + len + " ký tự): nên có loại hàng + thương hiệu + đặc điểm nổi bật (25–120 ký tự)");
        if (len > 120) tips.add("Tên sản phẩm quá dài (" + len + " ký tự): nên rút gọn dưới 120 ký tự, bỏ từ lặp lại");
        if (hasRepeatedWord(name)) tips.add("Tên sản phẩm lặp lại từ, có thể bị xem là nhồi từ khóa");

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("days", DAYS);
        res.put("keywords", out);
        res.put("tips", tips);
        res.put("source", source);
        return res;
    }

    /** match: the keyword describes this product (its words are in the name, or in the name + description); otherwise related. */
    record Scored(Keyword kw, double score, boolean match) { }

    /**
     * Relevant keywords, best first. text: normalised name + description; name: normalised name;
     * categoryTexts: normalised names of the category's products (a "related" keyword must find some of them).
     */
    static List<Scored> rank(List<Keyword> all, String text, String name, List<String> categoryTexts) {
        Set<String> nameTokens = tokens(name);
        Set<String> textTokens = tokens(text);
        List<Scored> scored = new ArrayList<>();
        for (Keyword k : all) {
            Set<String> kt = tokens(k.key());
            if (kt.isEmpty()) continue;
            double nameHit = kt.stream().filter(nameTokens::contains).count() / (double) kt.size();
            boolean allInText = textTokens.containsAll(kt);
            boolean match = nameHit == 1 || (nameHit >= 0.5 && allInText);
            long matches = categoryTexts.stream().filter(t -> contains(t, k.key())).count();
            boolean related = !match && matches > 0 && nameHit > 0;
            if (!match && !related) continue;
            double score = k.searches() * (match ? 1.0 : 0.35) * (0.4 + nameHit) * (kt.size() > 1 ? 1.2 : 1);
            scored.add(new Scored(k, score, match));
        }
        scored.sort(Comparator.comparing(Scored::match).reversed().thenComparing(Comparator.comparingDouble(Scored::score).reversed()));
        return scored;
    }

    /** No category chosen yet: the most common category among products whose name starts like this one. */
    private Long guessCategory(String name) {
        String[] w = name.split(" ");
        if (w.length == 0 || w[0].length() < 2) return null;
        String prefix = w.length >= 2 ? w[0] + " " + w[1] : w[0];
        List<Long> ids = jdbc.queryForList("SELECT category_id FROM products WHERE active = true AND category_id IS NOT NULL "
                + "AND (' ' || search_text || ' ') LIKE ? GROUP BY category_id ORDER BY COUNT(*) DESC LIMIT 1", Long.class, "% " + prefix + " %");
        return ids.isEmpty() ? null : ids.get(0);
    }

    static String norm(String s) {
        if (s == null) return "";
        return TextNormalizer.normalize(s).replaceAll("[^a-z0-9 ]+", " ").replaceAll("\\s+", " ").trim();
    }

    private static Set<String> tokens(String s) {
        return Arrays.stream(norm(s).split(" ")).filter(w -> w.length() >= 2).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** whole words: "ao thun" is in "ao thun nam", not in "bao thung" */
    static boolean contains(String text, String key) {
        if (text == null || text.isEmpty() || key == null || key.isEmpty()) return false;
        return (" " + norm(text) + " ").contains(" " + norm(key) + " ");
    }

    private static boolean hasRepeatedWord(String name) {
        if (name == null) return false;
        Map<String, Integer> c = new HashMap<>();
        for (String w : norm(name).split(" ")) if (w.length() >= 3) c.merge(w, 1, Integer::sum);
        return c.values().stream().anyMatch(v -> v >= 3);
    }
}
