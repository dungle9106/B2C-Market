package com.marketplace.backend.service.spec;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketplace.backend.entity.Category;
import com.marketplace.backend.repository.CategoryRepository;
import com.marketplace.backend.service.AIService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.*;
import java.util.stream.Collectors;

/**
 * "Thông số kỹ thuật": the fields a category asks for, filling them from a product's name and description
 * (SpecExtractor rules, then an LLM for the blanks when one is configured), and the backfill of products created
 * before specifications existed (rules + demo/product-specs.json, the published specs of the demo catalogue's
 * electronics) - run once by itself when no product has specs yet, and from the admin API.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SpecService {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final CategoryRepository categories;
    private final AIService aiService;
    private final JdbcTemplate jdbc;
    private final NluModelClient nluModel;

    /** The specs the trained description model reads (review-ai-service/app/nlu.py); the others stay with the rules. */
    private static final Set<String> MODEL_KEYS = Set.of("ram_gb", "storage_gb", "battery_mah", "screen_inch", "camera_mp", "power_w", "volume_ml");

    private volatile Map<String, Map<String, String>> curated;

    /** The fields for a category, [{key, label, unit, numeric}]. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> template(Long categoryId) {
        Category c = categoryId == null ? null : categories.findById(categoryId).orElse(null);
        return fields(c).stream().map(f -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", f.key());
            m.put("label", f.label());
            m.put("unit", f.unit());
            m.put("numeric", f.numeric());
            return m;
        }).toList();
    }

    private static List<SpecCatalog.Field> fields(Category c) {
        return SpecCatalog.template(c == null ? null : c.getName(), c == null || c.getParent() == null ? null : c.getParent().getName());
    }

    /**
     * The seller's "AI điền thông số": what the name and description say. Rules first; an LLM (if configured) fills the
     * category's fields the rules left blank. The trained description model joins the rules first when its policy says
     * it reads better. { specs, fields, source: rule | model | ai, found }
     */
    @Transactional(readOnly = true)
    public Map<String, Object> suggest(String name, String description, Long categoryId) {
        Category c = categoryId == null ? null : categories.findById(categoryId).orElse(null);
        List<SpecCatalog.Field> fields = fields(c);
        Map<String, String> specs = new LinkedHashMap<>(SpecExtractor.extract(name, description));
        String source = "rule";
        // the trained model, as its policy says (chosen on descriptions it never saw: used only if it beats the rules)
        var learned = nluModel.extract(name, description).orElse(null);
        if (learned != null && !"rules".equals(learned.policy()) && !learned.specs().isEmpty()) {
            Map<String, String> joined = join(specs, learned.specs(), learned.policy());
            specs.clear();
            specs.putAll(joined);
            source = "model";
        }
        List<SpecCatalog.Field> missing = fields.stream().filter(f -> !specs.containsKey(f.key())).toList();
        if (!missing.isEmpty() && name != null && !name.isBlank()) {
            Map<String, String> ai = askAi(name, description, missing);
            if (!ai.isEmpty()) {
                ai.forEach(specs::putIfAbsent);
                source = "ai";
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("specs", SpecCatalog.clean(specs));
        out.put("fields", template(categoryId));
        out.put("source", source);
        out.put("found", SpecCatalog.clean(specs).size());
        return out;
    }

    /** "model": the model alone for the numbers it reads ("Sạc nhanh 33W" is not the phone's power); "model+rules":
     *  the model first, the rules fill; "rules+model": the rules first, the model fills. */
    static Map<String, String> join(Map<String, String> rules, Map<String, String> model, String policy) {
        Map<String, String> out = new LinkedHashMap<>(rules);
        switch (policy) {
            case "model" -> {
                out.keySet().removeAll(MODEL_KEYS);
                out.putAll(model);
            }
            case "model+rules" -> out.putAll(model);
            default -> model.forEach(out::putIfAbsent);
        }
        return out;
    }

    private Map<String, String> askAi(String name, String description, List<SpecCatalog.Field> missing) {
        String keys = missing.stream().map(f -> "\"" + f.key() + "\": " + f.label() + (f.numeric() ? " (chỉ số, đơn vị " + f.unit() + ")" : ""))
                .collect(Collectors.joining("; "));
        String answer = aiService.completeOrNull(
                "Bạn trích thông số kỹ thuật sản phẩm cho sàn thương mại điện tử. Chỉ trả về một đối tượng JSON, không giải thích. "
                        + "Chỉ điền thông số có trong tên/mô tả hoặc là thông số công bố chính thức của đúng mẫu sản phẩm đó; không chắc thì bỏ khóa đó. "
                        + "Các khóa: " + keys,
                "Tên: " + name + (description == null ? "" : "\nMô tả: " + description.substring(0, Math.min(1500, description.length()))));
        if (answer == null) return Map.of();
        int a = answer.indexOf('{'), b = answer.lastIndexOf('}');
        if (a < 0 || b <= a) return Map.of();
        try {
            Map<String, Object> raw = JSON.readValue(answer.substring(a, b + 1), new TypeReference<>() {});
            Set<String> allowed = missing.stream().map(SpecCatalog.Field::key).collect(Collectors.toSet());
            raw.keySet().retainAll(allowed);
            return SpecCatalog.clean(raw);
        } catch (Exception e) {
            return Map.of();
        }
    }

    // ==================== backfill ====================

    /** Once, by itself: the catalogue has products but none has specifications yet. */
    @EventListener(ApplicationReadyEvent.class)
    public void backfillIfEmpty() {
        try {
            Integer with = jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE specs IS NOT NULL AND specs::text <> '{}'", Integer.class);
            Integer all = jdbc.queryForObject("SELECT COUNT(*) FROM products", Integer.class);
            if (with != null && with == 0 && all != null && all > 0) {
                Map<String, Object> r = backfill(false);
                log.info("Product specifications filled in: {}", r);
            }
        } catch (Exception e) {
            log.warn("Specification backfill skipped: {}", e.getMessage());
        }
    }

    /** Rules + curated specs for every product (overwrite: also those that have some). { products, filled, curated } */
    public Map<String, Object> backfill(boolean overwrite) {
        Map<String, Map<String, String>> known = curated();
        int[] filled = {0}, fromList = {0};
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, name, description, specs::text AS specs FROM products" + (overwrite ? "" : " WHERE specs IS NULL OR specs::text = '{}'"));
        for (Map<String, Object> r : rows) {
            Map<String, String> specs = new LinkedHashMap<>(SpecExtractor.extract((String) r.get("name"), (String) r.get("description")));
            Map<String, String> listed = known.get(((String) r.get("name")).trim());
            if (listed != null) {
                // the demo descriptions' weights and sizes are made up ("điện thoại 9 kg"): the published specs replace them
                specs.keySet().removeAll(Set.of("weight", "size"));
                specs.putAll(listed);
                fromList[0]++;
            }
            specs = SpecCatalog.clean(specs);
            if (specs.isEmpty()) continue;
            try {
                jdbc.update("UPDATE products SET specs = ?::jsonb WHERE id = ?", JSON.writeValueAsString(specs), r.get("id"));
                filled[0]++;
            } catch (Exception e) {
                log.warn("Specs of product {}: {}", r.get("id"), e.getMessage());
            }
        }
        return Map.of("products", rows.size(), "filled", filled[0], "curated", fromList[0]);
    }

    /** product name -> published specs (demo catalogue). */
    Map<String, Map<String, String>> curated() {
        if (curated == null) {
            try (InputStream in = new ClassPathResource("demo/product-specs.json").getInputStream()) {
                Map<String, Map<String, Object>> raw = JSON.readValue(in, new TypeReference<>() {});
                Map<String, Map<String, String>> m = new HashMap<>();
                raw.forEach((k, v) -> m.put(k.trim(), SpecCatalog.clean(v)));
                curated = m;
            } catch (Exception e) {
                curated = Map.of();
            }
        }
        return curated;
    }
}
