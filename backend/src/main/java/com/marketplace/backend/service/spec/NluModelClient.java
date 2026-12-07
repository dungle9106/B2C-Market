package com.marketplace.backend.service.spec;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketplace.backend.entity.PlatformSetting;
import com.marketplace.backend.repository.PlatformSettingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Shoppi's own language models (review-ai-service/app/nlu.py, trained by train_from_db.py nlu specs):
 *   parse    a buyer's question: the category asked, the specs and the price range, the preferences
 *   extract  the specs stated in a product description
 * Each answer carries the policy chosen when the model was trained, on data it never saw: "rules" (the model did
 * not beat the rules: not used), "rules+model" (the rules, the model fills what they missed), "model+rules",
 * "model". Optional and fast to give up: without the service, when it is down (then not asked again for a minute)
 * or switched off by an admin (setting ai.nlu.mode = off), the rules work alone as before.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NluModelClient {

    public static final String MODE_KEY = "ai.nlu.mode";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration ASK = Duration.ofMillis(1500);

    private final WebClient webClient;
    private final PlatformSettingRepository settings;

    @Value("${app.review-ai.url:}")
    private String serviceUrl;

    private volatile long downUntil;
    private volatile String mode;
    private volatile long modeReadAt;

    /** What the question model read. slots: ram_gb, storage_gb, battery_mah, camera_mp, screen_inch, price_min, price_max. */
    public record Parse(String category, Long categoryId, double probability, double threshold, Map<String, BigDecimal> slots,
                        List<String> prefs, List<String> strip, String policy, String prefsPolicy) {
        /** The category is trusted (above the threshold chosen on validation) and a product is asked for. */
        public boolean confident() {
            return categoryId != null && !"NONE".equals(category) && probability >= threshold;
        }

        public boolean uses(String p) {
            return p != null && !p.equals("rules");
        }
    }

    public record Extract(Map<String, String> specs, String policy) {}

    public boolean enabled() {
        return serviceUrl != null && !serviceUrl.isBlank() && !"off".equals(mode()) && System.currentTimeMillis() >= downUntil;
    }

    public Optional<Parse> parse(String text) {
        if (!enabled() || text == null || text.isBlank()) return Optional.empty();
        try {
            JsonNode n = post("/nlu/parse", Map.of("text", text));
            Map<String, BigDecimal> slots = new LinkedHashMap<>();
            n.path("slots").fields().forEachRemaining(e -> slots.put(e.getKey(), e.getValue().decimalValue()));
            JsonNode cat = n.path("category");
            return Optional.of(new Parse(cat.path("name").asText(null), cat.path("id").isNumber() ? cat.path("id").asLong() : null,
                    cat.path("prob").asDouble(0), n.path("threshold").asDouble(1), slots, strings(n.path("prefs")), strings(n.path("strip")),
                    n.path("policy").asText("rules"), n.path("prefsPolicy").asText("rules")));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public Optional<Extract> extract(String name, String description) {
        if (!enabled()) return Optional.empty();
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("name", name == null ? "" : name);
            body.put("description", description == null ? "" : description.substring(0, Math.min(20000, description.length())));
            JsonNode n = post("/specs/extract", body);
            Map<String, String> specs = new LinkedHashMap<>();
            n.path("specs").fields().forEachRemaining(e -> specs.put(e.getKey(), e.getValue().asText()));
            return Optional.of(new Extract(SpecCatalog.clean(specs), n.path("policy").asText("rules")));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** For the admin page: mode, whether the service answers, the models' test scores and policies. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode());
        out.put("configured", serviceUrl != null && !serviceUrl.isBlank());
        if (!(boolean) out.get("configured")) return out;
        try {
            String raw = webClient.get().uri(base() + "/nlu/status").retrieve().bodyToMono(String.class).block(Duration.ofSeconds(5));
            out.putAll(JSON.readValue(raw, Map.class));
            out.put("down", false);
        } catch (Exception e) {
            out.put("down", true);
        }
        return out;
    }

    /** auto: follow the policy chosen at training; off: rules only. */
    public Map<String, Object> setMode(String value, Long adminId) {
        String m = "off".equalsIgnoreCase(value) ? "off" : "auto";
        PlatformSetting s = settings.findById(MODE_KEY).orElseGet(PlatformSetting::new);
        s.setKey(MODE_KEY);
        s.setValue(m);
        s.setUpdatedAt(LocalDateTime.now());
        s.setUpdatedBy(adminId);
        settings.save(s);
        mode = m;
        modeReadAt = System.currentTimeMillis();
        downUntil = 0;
        return status();
    }

    private String mode() {
        long now = System.currentTimeMillis();
        if (mode == null || now - modeReadAt > 15_000) {
            try {
                mode = settings.findById(MODE_KEY).map(PlatformSetting::getValue).orElse("auto");
            } catch (Exception e) {
                mode = "auto";
            }
            modeReadAt = now;
        }
        return mode;
    }

    private JsonNode post(String path, Object body) throws Exception {
        try {
            String raw = webClient.post().uri(base() + path).bodyValue(body).retrieve().bodyToMono(String.class).block(ASK);
            return JSON.readTree(raw);
        } catch (Exception e) {
            // down or not trained: the rules alone for a minute, without waiting on every message
            downUntil = System.currentTimeMillis() + 60_000;
            log.debug("Language model unavailable ({}): {}", path, e.getMessage());
            throw e;
        }
    }

    private String base() {
        return serviceUrl.endsWith("/") ? serviceUrl.substring(0, serviceUrl.length() - 1) : serviceUrl;
    }

    private static List<String> strings(JsonNode n) {
        List<String> out = new ArrayList<>();
        n.forEach(x -> out.add(x.asText()));
        return out;
    }
}
