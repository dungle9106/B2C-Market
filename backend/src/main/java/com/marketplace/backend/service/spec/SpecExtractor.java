package com.marketplace.backend.service.spec;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads specifications out of a product's name and description without AI: labelled lines ("Thương hiệu: Apple",
 * "Chất liệu: cotton") and the usual ways sellers write numbers ("8GB/256GB", "RAM 16GB", "pin 5000mAh", "6.1 inch",
 * "camera 48MP", "500ml"). SpecService adds what an LLM finds when one is configured.
 */
public final class SpecExtractor {

    private SpecExtractor() {}

    // "Label: value" up to the next " - ", line end, or a sentence end
    private static final String VALUE = "\\s*[:：]\\s*([^\\n]+?)(?=\\s+-\\s|\\s*\\n|\\.\\s|$)";
    private static final Map<String, Pattern> LABELLED = new LinkedHashMap<>();

    static {
        label("brand", "thương hiệu|nhãn hiệu|hãng sản xuất|hãng");
        label("origin", "xuất xứ|sản xuất tại|nơi sản xuất");
        label("material", "chất liệu");
        label("size", "kích thước");
        label("weight", "trọng lượng");
        label("net_weight", "khối lượng tịnh|khối lượng");
        label("chip", "chip|cpu|vi xử lý|bộ vi xử lý");
        label("os", "hệ điều hành");
        label("gpu", "card đồ họa|card màn hình|gpu");
        label("connection", "kết nối");
        label("skin_type", "loại da|da phù hợp");
        label("author", "tác giả");
        label("publisher", "nhà xuất bản|nxb");
        label("age", "độ tuổi|độ tuổi phù hợp");
        label("expiry", "hạn sử dụng|hsd");
        label("fit", "kiểu dáng|form");
        label("resolution", "độ phân giải");
    }

    private static void label(String key, String labels) {
        LABELLED.put(key, Pattern.compile("(?iu)(?:^|[\\s\\-•])(?:" + labels + ")" + VALUE));
    }

    private static final Pattern WARRANTY = Pattern.compile("(?iu)bảo hành\\s*:?\\s*(\\d+\\s*(?:tháng|năm|ngày)|trọn đời)");
    private static final Pattern RAM_STORAGE = Pattern.compile("(?i)\\b(\\d{1,2})\\s*GB\\s*/\\s*(\\d{2,4})\\s*(GB|TB)\\b|\\b(\\d{1,2})\\s*GB\\s*/\\s*(\\d)\\s*(TB)\\b");
    private static final Pattern RAM = Pattern.compile("(?i)\\bRAM\\s*:?\\s*(\\d{1,3})\\s*GB\\b|\\b(\\d{1,3})\\s*GB\\s*RAM\\b");
    private static final Pattern STORAGE = Pattern.compile("(?iu)\\b(?:SSD|ROM|bộ nhớ(?: trong)?|ổ cứng|dung lượng)\\s*:?\\s*(\\d{1,4})\\s*(GB|TB)\\b|\\b(\\d{1,4})\\s*(GB|TB)\\s*(?:SSD|ROM)\\b");
    private static final Pattern BARE_STORAGE = Pattern.compile("(?i)\\b(32|64|128|256|512|1024|1|2)\\s*(GB|TB)\\b");
    private static final Pattern BATTERY = Pattern.compile("(?i)\\b(\\d{3,5})\\s*mAh\\b");
    private static final Pattern BATTERY_HOURS = Pattern.compile("(?iu)\\b(?:pin|thời lượng pin|nghe nhạc)[^\\d\\n]{0,20}(\\d{1,3}(?:[.,]\\d)?)\\s*(?:giờ|h)\\b");
    private static final Pattern SCREEN = Pattern.compile("(?iu)\\b(\\d{1,2}(?:[.,]\\d{1,2})?)\\s*(?:inch|\"|”|'')(?![a-z])");
    private static final Pattern CAMERA = Pattern.compile("(?i)\\b(\\d{1,3})\\s*MP\\b");
    private static final Pattern VOLUME = Pattern.compile("(?iu)\\b(\\d{1,4}(?:[.,]\\d)?)\\s*(ml|l|lít)\\b");
    private static final Pattern POWER = Pattern.compile("(?i)\\b(\\d{1,4})\\s*W\\b");
    private static final Pattern PAGES = Pattern.compile("(?iu)\\b(\\d{2,4})\\s*trang\\b");

    /** What the text says, by key (SpecCatalog), numbers in the field's unit. */
    public static Map<String, String> extract(String name, String description) {
        String text = Objects.toString(name, "") + "\n" + Objects.toString(description, "");
        Map<String, String> out = new LinkedHashMap<>();
        LABELLED.forEach((key, p) -> {
            Matcher m = p.matcher(text);
            if (m.find()) {
                String v = m.group(1).trim().replaceAll("[\\s,;]+$", "");
                if (!v.isEmpty() && v.length() <= 80) out.put(key, v);
            }
        });
        Matcher m = WARRANTY.matcher(text);
        if (m.find()) out.put("warranty", m.group(1).trim());

        m = RAM_STORAGE.matcher(text);
        if (m.find()) {
            boolean first = m.group(1) != null;
            out.put("ram_gb", first ? m.group(1) : m.group(4));
            String size = first ? m.group(2) : m.group(5);
            String unit = first ? m.group(3) : m.group(6);
            out.put("storage_gb", unit.equalsIgnoreCase("TB") ? String.valueOf(Integer.parseInt(size) * 1024) : size);
        }
        m = RAM.matcher(text);
        if (!out.containsKey("ram_gb") && m.find()) out.put("ram_gb", m.group(1) != null ? m.group(1) : m.group(2));
        m = STORAGE.matcher(text);
        if (!out.containsKey("storage_gb") && m.find()) {
            String size = m.group(1) != null ? m.group(1) : m.group(3);
            String unit = m.group(1) != null ? m.group(2) : m.group(4);
            out.put("storage_gb", unit.equalsIgnoreCase("TB") ? String.valueOf(Integer.parseInt(size) * 1024) : size);
        }
        // a phone/drive named "... 128GB": its storage, when it is not the RAM already read
        m = BARE_STORAGE.matcher(Objects.toString(name, ""));
        if (!out.containsKey("storage_gb") && m.find() && !m.group(1).equals(out.get("ram_gb"))) {
            int n = Integer.parseInt(m.group(1));
            out.put("storage_gb", String.valueOf(m.group(2).equalsIgnoreCase("TB") ? n * 1024 : n));
        }
        first(BATTERY, text, 1).ifPresent(v -> out.put("battery_mah", v));
        first(BATTERY_HOURS, text, 1).ifPresent(v -> out.put("battery_hours", v.replace(',', '.')));
        first(SCREEN, text, 1).ifPresent(v -> {
            double d = Double.parseDouble(v.replace(',', '.'));
            if (d >= 1 && d <= 100) out.put("screen_inch", v.replace(',', '.'));
        });
        first(CAMERA, text, 1).ifPresent(v -> out.put("camera_mp", v));
        m = VOLUME.matcher(text);
        if (m.find()) {
            double v = Double.parseDouble(m.group(1).replace(',', '.'));
            if (!m.group(2).equalsIgnoreCase("ml")) v *= 1000;
            if (v > 0 && v <= 50_000) out.put("volume_ml", stripZeros(v));
        }
        first(POWER, text, 1).ifPresent(v -> out.put("power_w", v));
        first(PAGES, text, 1).ifPresent(v -> out.put("pages", v));
        return SpecCatalog.clean(out);
    }

    private static Optional<String> first(Pattern p, String text, int group) {
        Matcher m = p.matcher(text);
        return m.find() ? Optional.ofNullable(m.group(group)) : Optional.empty();
    }

    private static String stripZeros(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }
}
