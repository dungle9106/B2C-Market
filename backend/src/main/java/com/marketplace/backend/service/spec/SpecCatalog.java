package com.marketplace.backend.service.spec;

import com.marketplace.backend.util.TextNormalizer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * The technical specifications a product can have ("Thông số kỹ thuật"), and which ones each kind of product asks for.
 * Stored on the product as key -> value (Product.specs); numeric keys hold a plain number in their unit
 * (ram_gb "16", battery_mah "5000") so the shopping assistant can filter "RAM từ 16GB", "pin trên 5000mAh".
 * Pure data, no database: the seller form, the extractor, the assistant and the product page share it.
 */
public final class SpecCatalog {

    private SpecCatalog() {}

    /** One specification. unit: shown after numeric values; numeric: the value is a number (filterable). */
    public record Field(String key, String label, String unit, boolean numeric) {}

    // the display order on the product page and in comparisons
    static final List<Field> FIELDS = List.of(
            new Field("brand", "Thương hiệu", null, false),
            new Field("chip", "Chip / CPU", null, false),
            new Field("ram_gb", "RAM", "GB", true),
            new Field("storage_gb", "Bộ nhớ trong", "GB", true),
            new Field("screen_inch", "Màn hình", "inch", true),
            new Field("resolution", "Độ phân giải", null, false),
            new Field("gpu", "Card đồ họa", null, false),
            new Field("battery_mah", "Dung lượng pin", "mAh", true),
            new Field("battery_hours", "Thời lượng pin", "giờ", true),
            new Field("camera_mp", "Camera chính", "MP", true),
            new Field("os", "Hệ điều hành", null, false),
            new Field("connection", "Kết nối", null, false),
            new Field("anc", "Chống ồn chủ động", null, false),
            new Field("water_resistance", "Kháng nước", null, false),
            new Field("power_w", "Công suất", "W", true),
            new Field("material", "Chất liệu", null, false),
            new Field("fit", "Kiểu dáng", null, false),
            new Field("volume_ml", "Dung tích", "ml", true),
            new Field("net_weight", "Khối lượng tịnh", null, false),
            new Field("skin_type", "Loại da phù hợp", null, false),
            new Field("author", "Tác giả", null, false),
            new Field("publisher", "Nhà xuất bản", null, false),
            new Field("pages", "Số trang", "trang", true),
            new Field("age", "Độ tuổi phù hợp", null, false),
            new Field("weight", "Trọng lượng", null, false),
            new Field("size", "Kích thước", null, false),
            new Field("origin", "Xuất xứ", null, false),
            new Field("expiry", "Hạn sử dụng", null, false),
            new Field("warranty", "Bảo hành", null, false));

    static final Map<String, Field> BY_KEY = new LinkedHashMap<>();

    static {
        FIELDS.forEach(f -> BY_KEY.put(f.key(), f));
    }

    /** Every field, in display order. */
    public static List<Field> fields() {
        return FIELDS;
    }

    public static Field field(String key) {
        return BY_KEY.get(key);
    }

    public static boolean known(String key) {
        return BY_KEY.containsKey(key);
    }

    // kind of product (accent-free words of its category, then of the parent) -> the fields its sellers fill in.
    // "key:Label" renames a field for that kind (a laptop's storage is its SSD).
    private record Kind(List<String> words, List<String> fields) {}

    private static final List<Kind> KINDS = List.of(
            new Kind(List.of("dien thoai"), List.of("brand", "chip", "ram_gb", "storage_gb", "screen_inch", "battery_mah", "camera_mp", "os", "warranty")),
            new Kind(List.of("laptop", "may tinh"), List.of("brand", "chip:CPU", "ram_gb", "storage_gb:Ổ cứng SSD", "screen_inch", "gpu", "os", "weight", "warranty")),
            new Kind(List.of("tai nghe", "loa"), List.of("brand", "connection", "battery_hours", "anc", "water_resistance", "warranty")),
            new Kind(List.of("phu kien dien tu"), List.of("brand", "connection", "power_w", "storage_gb:Dung lượng", "battery_mah", "warranty")),
            new Kind(List.of("dong ho"), List.of("brand", "material", "water_resistance", "battery_hours", "size", "warranty")),
            new Kind(List.of("may anh", "camera"), List.of("brand", "camera_mp:Độ phân giải cảm biến", "resolution:Quay video", "connection", "weight", "warranty")),
            new Kind(List.of("game"), List.of("brand", "connection", "storage_gb:Dung lượng", "warranty")),
            new Kind(List.of("thiet bi dien", "dung cu", "may hut bui", "quat"), List.of("brand", "power_w", "size", "weight", "origin", "warranty")),
            new Kind(List.of("thoi trang", "balo", "tui", "trang suc", "giay"), List.of("brand", "material", "fit", "size", "origin")),
            new Kind(List.of("my pham", "suc khoe", "cham soc"), List.of("brand", "volume_ml", "skin_type", "origin", "expiry")),
            new Kind(List.of("sach"), List.of("author", "publisher", "pages", "size")),
            new Kind(List.of("do choi", "me be"), List.of("brand", "age", "material", "origin")),
            new Kind(List.of("bach hoa", "giat giu", "thu cung", "do uong", "an vat"), List.of("brand", "net_weight", "volume_ml", "origin", "expiry")));

    private static final List<String> DEFAULT = List.of("brand", "material", "size", "weight", "origin", "warranty");

    /** The fields for a category (its name, then its parent's name), labels adjusted for that kind of product. */
    public static List<Field> template(String categoryName, String parentName) {
        List<String> keys = kindOf(TextNormalizer.normalize(Objects.toString(categoryName, "")));
        if (keys == null) keys = kindOf(TextNormalizer.normalize(Objects.toString(parentName, "")));
        if (keys == null) keys = DEFAULT;
        List<Field> out = new ArrayList<>();
        for (String k : keys) {
            String[] kv = k.split(":", 2);
            Field f = BY_KEY.get(kv[0]);
            out.add(kv.length == 2 ? new Field(f.key(), kv[1], f.unit(), f.numeric()) : f);
        }
        return out;
    }

    private static List<String> kindOf(String norm) {
        if (norm.isBlank()) return null;
        String s = " " + norm.replaceAll("[^a-z0-9]+", " ").trim() + " ";
        for (Kind k : KINDS) for (String w : k.words()) if (s.contains(" " + w + " ")) return k.fields();
        return null;
    }

    /** Only known keys with a value; numeric values reduced to a plain number ("16 GB" -> "16"), others trimmed. */
    public static Map<String, String> clean(Map<String, ?> in) {
        Map<String, String> out = new LinkedHashMap<>();
        if (in == null) return out;
        for (Field f : FIELDS) {
            Object raw = in.get(f.key());
            if (raw == null) continue;
            String v = raw.toString().trim();
            if (v.isEmpty()) continue;
            if (f.numeric()) {
                BigDecimal n = number(v, f.key());
                if (n == null) continue;
                v = n.stripTrailingZeros().toPlainString();
            } else if (v.length() > 120) {
                v = v.substring(0, 120);
            }
            out.put(f.key(), v);
        }
        return out;
    }

    /** A number in a value: "16GB" -> 16, "1 TB" (storage) -> 1024, "6,1 inch" -> 6.1. */
    static BigDecimal number(String v, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+(?:[.,]\\d+)?)").matcher(v);
        if (!m.find()) return null;
        BigDecimal n = new BigDecimal(m.group(1).replace(',', '.'));
        if (key.endsWith("_gb") && v.toLowerCase(Locale.ROOT).matches(".*\\d\\s*tb.*")) n = n.multiply(BigDecimal.valueOf(1024));
        return n;
    }

    /** "16" GB -> "16 GB", 1024 GB -> "1 TB". */
    public static String format(String key, String value) {
        Field f = BY_KEY.get(key);
        if (f == null || !f.numeric() || f.unit() == null) return value;
        try {
            BigDecimal n = new BigDecimal(value);
            if (key.endsWith("_gb") && n.compareTo(BigDecimal.valueOf(1024)) >= 0 && n.remainder(BigDecimal.valueOf(1024)).signum() == 0) {
                return n.divide(BigDecimal.valueOf(1024), 0, RoundingMode.DOWN).toPlainString() + " TB";
            }
            return n.stripTrailingZeros().toPlainString() + " " + f.unit();
        } catch (NumberFormatException e) {
            return value;
        }
    }

    /** [{key, label, value}] in display order, for the product page / comparison. */
    public static List<Map<String, String>> display(Map<String, String> specs) {
        List<Map<String, String>> out = new ArrayList<>();
        if (specs == null || specs.isEmpty()) return out;
        for (Field f : FIELDS) {
            String v = specs.get(f.key());
            if (v != null && !v.isBlank()) out.add(Map.of("key", f.key(), "label", f.label(), "value", format(f.key(), v)));
        }
        return out;
    }

    /** "RAM 16 GB · Bộ nhớ trong 512 GB" - the numeric specs, for the assistant's answers. */
    public static String summary(Map<String, String> specs, int max) {
        if (specs == null) return "";
        List<String> parts = new ArrayList<>();
        for (Field f : FIELDS) {
            String v = specs.get(f.key());
            if (v == null || v.isBlank() || !(f.numeric() || f.key().equals("chip"))) continue;
            parts.add(f.label() + " " + format(f.key(), v));
            if (parts.size() >= max) break;
        }
        return String.join(" · ", parts);
    }
}
