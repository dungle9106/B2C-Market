package com.marketplace.backend.service.spec;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The specification part of a buyer's question, read from accent-free text (TextNormalizer):
 *   requirements  "RAM 16GB", "SSD 512GB", "pin trên 5000mAh", "camera 48MP", "chống ồn"  -> filters
 *   preferences   "pin trâu", "camera đẹp", "màn hình lớn", "học lập trình", "chơi game" -> ordering
 * and the question without those phrases (`rest`), so the keyword search only sees the kind of product ("laptop").
 */
public record SpecQuery(List<Requirement> requirements, List<String> preferences, String rest) {

    /** key >= min (and <= max when set); text: the value contains it (accent-free). */
    public record Requirement(String key, BigDecimal min, BigDecimal max, String text) {
        boolean test(Map<String, String> specs) {
            String v = specs == null ? null : specs.get(key);
            if (v == null || v.isBlank()) return false;
            if (text != null) return com.marketplace.backend.util.TextNormalizer.normalize(v).contains(text);
            try {
                BigDecimal n = new BigDecimal(v);
                return (min == null || n.compareTo(min) >= 0) && (max == null || n.compareTo(max) <= 0);
            } catch (NumberFormatException e) {
                return false;
            }
        }

        public String describe() {
            SpecCatalog.Field f = SpecCatalog.field(key);
            String label = key.equals("storage_gb") ? "bộ nhớ/SSD" : f.label();
            if (text != null) return label + " có";
            if (min != null && max != null) return label + " " + SpecCatalog.format(key, min.toPlainString()) + "–" + SpecCatalog.format(key, max.toPlainString());
            if (min != null) return label + " từ " + SpecCatalog.format(key, min.toPlainString());
            return label + " đến " + SpecCatalog.format(key, max.toPlainString());
        }
    }

    public static final SpecQuery NONE = new SpecQuery(List.of(), List.of(), "");

    public boolean isEmpty() {
        return requirements.isEmpty() && preferences.isEmpty();
    }

    private static final String MIN_WORDS = "(?:tu|tren|it nhat|toi thieu|>=?)?\\s*";
    private static final Pattern RAM = Pattern.compile("\\bram\\s*" + MIN_WORDS + "(\\d{1,3})\\s*(?:gb|g)?\\b|\\b(\\d{1,3})\\s*(?:gb|g)\\s*ram\\b");
    private static final Pattern STORAGE = Pattern.compile("\\b(?:ssd|rom|bo nho(?: trong)?|o cung|dung luong)\\s*" + MIN_WORDS
            + "(\\d{1,4})\\s*(gb|tb|g|t)\\b|\\b(\\d{1,4})\\s*(gb|tb)\\s*(?:ssd|rom|bo nho)\\b");
    private static final Pattern BARE_GB = Pattern.compile("\\b(32|64|128|256|512|1024|1|2)\\s*(gb|tb)\\b");
    private static final Pattern BATTERY = Pattern.compile("\\b(?:pin\\s*)?" + MIN_WORDS + "(\\d{4,5})\\s*mah\\b");
    private static final Pattern CAMERA = Pattern.compile("\\b(?:camera\\s*)?" + MIN_WORDS + "(\\d{1,3})\\s*mp\\b");
    private static final Pattern SCREEN = Pattern.compile("\\b(?:man hinh\\s*)?(tu|tren|duoi)?\\s*(\\d{1,2}(?:[.,]\\d)?)\\s*inch\\b");
    private static final Pattern ANC = Pattern.compile("\\bchong on\\b(?: chu dong)?");

    private static final Map<String, Pattern> PREFERENCES = new LinkedHashMap<>();

    static {
        PREFERENCES.put("battery", Pattern.compile("\\bpin (trau|tot|khoe|lau|ben|dung lau|cao|manh|xin|ngon)\\b"));
        PREFERENCES.put("camera_mp", Pattern.compile("\\b(camera|chup anh|chup hinh|chup) (dep|tot|xin|net|ngon|chat)\\b"));
        PREFERENCES.put("screen_inch", Pattern.compile("\\bman hinh (lon|to|rong)\\b"));
        // what the computer is for: more RAM first
        PREFERENCES.put("ram_gb", Pattern.compile("\\b(?:de |cho |phuc vu |chuyen )?(?:hoc |lam |viec )?(lap trinh|code|coding|do hoa|thiet ke|dung phim|edit video|choi game|gaming|chien game)\\b"));
    }

    // words that only frame the question ("ngân sách khoảng 15 triệu", "ưu tiên RAM 16GB")
    private static final Pattern FRAME = Pattern.compile("\\b(ngan sach|uu tien|yeu cau|cau hinh|thong so)\\b");

    public static SpecQuery parse(String norm) {
        if (norm == null || norm.isBlank()) return NONE;
        String s = " " + norm.replace(',', ' ').replaceAll("\\s+", " ") + " ";
        List<Requirement> req = new ArrayList<>();
        List<String> pref = new ArrayList<>();

        Matcher m = RAM.matcher(s);
        if (m.find()) {
            req.add(new Requirement("ram_gb", new BigDecimal(m.group(1) != null ? m.group(1) : m.group(2)), null, null));
            s = cut(s, m);
        }
        m = STORAGE.matcher(s);
        if (m.find()) {
            String n = m.group(1) != null ? m.group(1) : m.group(3);
            String unit = m.group(1) != null ? m.group(2) : m.group(4);
            req.add(new Requirement("storage_gb", gb(n, unit), null, null));
            // "ổ cứng 1TB": the drive is the product asked for, only the size is a filter
            s = cut(s, m) + (m.group().startsWith("o cung") ? " o cung" : "");
        } else if ((m = BARE_GB.matcher(s)).find() && gb(m.group(1), m.group(2)).compareTo(BigDecimal.valueOf(32)) >= 0) {
            req.add(new Requirement("storage_gb", gb(m.group(1), m.group(2)), null, null));
            s = cut(s, m);
        }
        m = BATTERY.matcher(s);
        if (m.find()) {
            req.add(new Requirement("battery_mah", new BigDecimal(m.group(1)), null, null));
            s = cut(s, m);
        }
        m = CAMERA.matcher(s);
        if (m.find()) {
            req.add(new Requirement("camera_mp", new BigDecimal(m.group(1)), null, null));
            s = cut(s, m);
        }
        m = SCREEN.matcher(s);
        if (m.find()) {
            BigDecimal n = new BigDecimal(m.group(2).replace(',', '.'));
            String dir = m.group(1);
            BigDecimal half = new BigDecimal("0.5");
            req.add("duoi".equals(dir) ? new Requirement("screen_inch", null, n, null)
                    : dir != null ? new Requirement("screen_inch", n, null, null)
                    : new Requirement("screen_inch", n.subtract(half), n.add(half), null));
            s = cut(s, m);
        }
        m = ANC.matcher(s);
        if (m.find()) {
            req.add(new Requirement("anc", null, null, "co"));
            s = cut(s, m);
        }
        for (Map.Entry<String, Pattern> e : PREFERENCES.entrySet()) {
            m = e.getValue().matcher(s);
            if (m.find()) {
                if (!pref.contains(e.getKey())) pref.add(e.getKey());
                s = cut(s, m);
            }
        }
        if (req.isEmpty() && pref.isEmpty()) return new SpecQuery(List.of(), List.of(), norm);
        s = FRAME.matcher(s).replaceAll(" ");
        return new SpecQuery(List.copyOf(req), List.copyOf(pref), s.replaceAll("\\s+", " ").trim());
    }

    /**
     * Joined with what the trained question model read (NluModelClient), as its policy says: "rules+model" the
     * rules' requirements, the model's for the specs they missed ("pin 5 nghìn mAh", "ram8gb rom256"); "model+rules"
     * the model's first; "model" the model's alone (the rules still read "chống ồn", which it does not know).
     * strip: the model's phrases, taken out of the searched words.
     */
    public SpecQuery withModel(Map<String, BigDecimal> slots, String policy, List<String> modelPrefs, String prefsPolicy, List<String> strip) {
        Map<String, Requirement> model = new LinkedHashMap<>();
        slots.forEach((k, v) -> {
            Requirement r = fromModel(k, v);
            if (r != null) model.put(k, r);
        });
        Map<String, Requirement> rules = new LinkedHashMap<>();
        requirements.forEach(r -> rules.put(r.key(), r));
        Map<String, Requirement> joined = switch (policy == null ? "rules" : policy) {
            case "rules+model" -> { Map<String, Requirement> m = new LinkedHashMap<>(rules); model.forEach(m::putIfAbsent); yield m; }
            case "model+rules" -> { Map<String, Requirement> m = new LinkedHashMap<>(model); rules.forEach(m::putIfAbsent); yield m; }
            case "model" -> { Map<String, Requirement> m = new LinkedHashMap<>(model); if (rules.containsKey("anc")) m.put("anc", rules.get("anc")); yield m; }
            default -> rules;
        };
        List<String> prefs = switch (prefsPolicy == null ? "rules" : prefsPolicy) {
            case "rules+model", "model+rules" -> new ArrayList<>(new LinkedHashSet<>(concat(preferences, modelPrefs)));
            case "model" -> List.copyOf(modelPrefs);
            default -> preferences;
        };
        if (joined.equals(rules) && prefs.equals(preferences)) return this;
        String s = " " + rest + " ";
        for (String phrase : strip) {
            String[] w = phrase.trim().split("\\s+");
            if (phrase.isBlank()) continue;
            s = s.replaceAll("(?<![a-z0-9])" + String.join("\\s*", Arrays.stream(w).map(Pattern::quote).toList()) + "(?![a-z0-9])", " ");
        }
        if (!prefs.isEmpty()) s = FRAME.matcher(s).replaceAll(" ");
        return new SpecQuery(List.copyOf(joined.values()), List.copyOf(prefs), s.replaceAll("\\s+", " ").trim());
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    /** A requirement as the rules would write it: a minimum, or the screen size give or take half an inch. */
    static Requirement fromModel(String key, BigDecimal v) {
        if (v == null || v.signum() <= 0) return null;
        BigDecimal n = v.stripTrailingZeros();
        return switch (key) {
            case "ram_gb", "storage_gb", "battery_mah", "camera_mp" -> new Requirement(key, n, null, null);
            case "screen_inch" -> new Requirement(key, n.subtract(new BigDecimal("0.5")), n.add(new BigDecimal("0.5")), null);
            default -> null;   // prices: the chatbot's price range
        };
    }

    private static String cut(String s, Matcher m) {
        return s.substring(0, m.start()) + " " + s.substring(m.end());
    }

    private static BigDecimal gb(String n, String unit) {
        BigDecimal v = new BigDecimal(n);
        return unit.startsWith("t") ? v.multiply(BigDecimal.valueOf(1024)) : v;
    }

    /** Meets every requirement. */
    public boolean matches(Map<String, String> specs) {
        return requirements.stream().allMatch(r -> r.test(specs));
    }

    /** Requirements met (for the "closest" products when none meets them all). */
    public int met(Map<String, String> specs) {
        return (int) requirements.stream().filter(r -> r.test(specs)).count();
    }

    /** Products ordered by the preferences (the first one counts most), stable otherwise. */
    public <T> List<T> order(List<T> items, java.util.function.Function<T, Map<String, String>> specsOf) {
        if (preferences.isEmpty()) return items;
        List<T> sorted = new ArrayList<>(items);
        Comparator<T> cmp = null;
        for (String p : preferences) {
            Comparator<T> c = Comparator.comparingDouble((T t) -> value(specsOf.apply(t), p)).reversed();
            cmp = cmp == null ? c : cmp.thenComparing(c);
        }
        sorted.sort(cmp);
        return sorted;
    }

    // "battery": mAh, or hours for headphones (scaled so a phone and a headset never compete: they are not in one search)
    static double value(Map<String, String> specs, String pref) {
        if (specs == null) return -1;
        String key = pref.equals("battery") ? (specs.containsKey("battery_mah") ? "battery_mah" : "battery_hours") : pref;
        try {
            return specs.containsKey(key) ? Double.parseDouble(specs.get(key)) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** "RAM từ 16 GB, bộ nhớ/SSD từ 512 GB" */
    public String describe() {
        List<String> parts = new ArrayList<>(requirements.stream().map(Requirement::describe).toList());
        for (String p : preferences) {
            parts.add(switch (p) {
                case "battery" -> "ưu tiên pin khỏe";
                case "camera_mp" -> "ưu tiên camera tốt";
                case "screen_inch" -> "ưu tiên màn hình lớn";
                default -> "ưu tiên RAM cao";
            });
        }
        return String.join(", ", parts);
    }
}
