package com.marketplace.backend.service.spec;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** How the trained models' answers join the rules, as the policy chosen at training says. */
class NluJoinTest {

    private static Map<String, BigDecimal> slots(Object... kv) {
        java.util.LinkedHashMap<String, BigDecimal> m = new java.util.LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], new BigDecimal(kv[i + 1].toString()));
        return m;
    }

    @Test
    void rulesFirstThenTheModelFillsWhatTheyMissed() {
        // "pin 5 nghin mah": the rules read nothing, the model reads 5000 mAh
        SpecQuery rules = SpecQuery.parse("dien thoai ram 8gb pin 5 nghin mah");
        SpecQuery joined = rules.withModel(slots("ram_gb", 12, "battery_mah", 5000), "rules+model", List.of(), "rules", List.of("pin 5 nghin mah"));
        assertThat(joined.requirements()).extracting(SpecQuery.Requirement::key).containsExactly("ram_gb", "battery_mah");
        assertThat(joined.requirements().get(0).min()).isEqualByComparingTo("8");   // the rules' RAM kept
        assertThat(joined.rest()).isEqualTo("dien thoai");
    }

    @Test
    void rulesPolicyIgnoresTheModel() {
        SpecQuery rules = SpecQuery.parse("laptop ram 16gb");
        assertThat(rules.withModel(slots("storage_gb", 512), "rules", List.of("ram_gb"), "rules", List.of())).isSameAs(rules);
    }

    @Test
    void stripsPhrasesWrittenWithoutSpaces() {
        SpecQuery joined = SpecQuery.parse("dt ram8gb rom256")
                .withModel(slots("ram_gb", 8, "storage_gb", 256), "rules+model", List.of(), "rules", List.of("ram 8 gb", "rom 256"));
        assertThat(joined.requirements()).extracting(SpecQuery.Requirement::key).contains("ram_gb", "storage_gb");
        assertThat(joined.rest()).isEqualTo("dt");
    }

    @Test
    void screenFromTheModelIsARange() {
        SpecQuery joined = SpecQuery.parse("dien thoai man hinh 6,5 inches")
                .withModel(slots("screen_inch", "6.5"), "rules+model", List.of(), "rules", List.of());
        SpecQuery.Requirement r = joined.requirements().get(0);
        assertThat(r.min()).isEqualByComparingTo("6.0");
        assertThat(r.max()).isEqualByComparingTo("7.0");
    }

    @Test
    void descriptionModelReplacesTheRulesNumbersUnderModelPolicy() {
        // "Sạc nhanh 33W" read as the phone's power by the rules; the model knows better
        Map<String, String> rules = Map.of("brand", "Xiaomi", "power_w", "33", "battery_mah", "0");
        Map<String, String> model = Map.of("battery_mah", "5000", "ram_gb", "8");
        assertThat(SpecService.join(rules, model, "model"))
                .containsEntry("brand", "Xiaomi").containsEntry("battery_mah", "5000").containsEntry("ram_gb", "8").doesNotContainKey("power_w");
        assertThat(SpecService.join(rules, model, "rules+model")).containsEntry("battery_mah", "0").containsEntry("power_w", "33");
    }
}
