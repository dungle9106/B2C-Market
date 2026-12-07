package com.marketplace.backend.service.spec;

import com.marketplace.backend.util.TextNormalizer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SpecTest {

    @Test
    void extractsLabelledLinesAndNumbers() {
        Map<String, String> s = SpecExtractor.extract("Laptop Apple MacBook Air M1 8GB/256GB 13.3 inch",
                "THÔNG TIN SẢN PHẨM - Thương hiệu: Apple - Trọng lượng: 1,29 kg - Bảo hành 12 tháng");
        assertEquals("Apple", s.get("brand"));
        assertEquals("8", s.get("ram_gb"));
        assertEquals("256", s.get("storage_gb"));
        assertEquals("13.3", s.get("screen_inch"));
        assertEquals("1,29 kg", s.get("weight"));
        assertEquals("12 tháng", s.get("warranty"));

        Map<String, String> phone = SpecExtractor.extract("Điện thoại X 128GB", "Pin 5000mAh, camera 50MP, RAM 6GB, màn hình 6,5\"");
        assertEquals("128", phone.get("storage_gb"));
        assertEquals("6", phone.get("ram_gb"));
        assertEquals("5000", phone.get("battery_mah"));
        assertEquals("50", phone.get("camera_mp"));
        assertEquals("6.5", phone.get("screen_inch"));

        assertEquals("500", SpecExtractor.extract("Nước giặt 500ml", "").get("volume_ml"));
        assertEquals("2048", SpecExtractor.extract("Ổ cứng di động 2TB", "").get("storage_gb"));
        // "3 in 1" is not a screen size
        assertNull(SpecExtractor.extract("Cáp sạc 3 in 1", "").get("screen_inch"));
    }

    @Test
    void templateDependsOnTheKindOfProduct() {
        List<String> laptop = SpecCatalog.template("Máy tính & Laptop", "Điện tử").stream().map(SpecCatalog.Field::label).toList();
        assertTrue(laptop.contains("CPU") && laptop.contains("Ổ cứng SSD"), laptop.toString());
        assertTrue(SpecCatalog.template("Chăm sóc da", "Mỹ phẩm").stream().anyMatch(f -> f.key().equals("volume_ml")));
        assertTrue(SpecCatalog.template("Đồ dùng cho bé", "Mẹ & Bé").stream().anyMatch(f -> f.key().equals("age")));
        assertEquals("1 TB", SpecCatalog.format("storage_gb", "1024"));
        assertEquals(Map.of("ram_gb", "16"), SpecCatalog.clean(Map.of("ram_gb", "16 GB", "unknown", "x")));
    }

    private static SpecQuery q(String text) {
        return SpecQuery.parse(TextNormalizer.normalize(text));
    }

    @Test
    void readsTheBuyersRequirements() {
        SpecQuery s = q("Tôi muốn mua laptop học lập trình, ngân sách khoảng 15 triệu, ưu tiên RAM 16GB và SSD 512GB");
        assertTrue(s.rest().contains("laptop"), s.rest());
        assertFalse(s.rest().contains("ram") || s.rest().contains("512") || s.rest().contains("lap trinh"), s.rest());
        assertTrue(s.rest().contains("15 trieu"), "the price stays for the price reader: " + s.rest());
        assertEquals(List.of("ram_gb"), s.preferences());
        Map<String, String> good = Map.of("ram_gb", "16", "storage_gb", "1024");
        Map<String, String> small = Map.of("ram_gb", "8", "storage_gb", "256");
        assertTrue(s.matches(good));
        assertFalse(s.matches(small));
        assertFalse(s.matches(Map.of()), "unknown specs never count as a match");

        SpecQuery phone = q("điện thoại pin trâu camera đẹp");
        assertEquals("dien thoai", phone.rest());
        assertEquals(List.of("battery", "camera_mp"), phone.preferences());
        List<Map<String, String>> ordered = phone.order(List.of(Map.of("battery_mah", "3000"), Map.of("battery_mah", "5000")), m -> m);
        assertEquals("5000", ordered.get(0).get("battery_mah"));

        assertTrue(q("tai nghe chống ồn").matches(Map.of("anc", "Có")));
        assertFalse(q("tai nghe chống ồn").matches(Map.of("anc", "Không")));
        assertTrue(q("áo thun nam").isEmpty());
        assertTrue(q("pin sạc dự phòng").isEmpty(), "a power bank is not a battery requirement");
    }
}
