package com.marketplace.backend.service;

import com.marketplace.backend.util.TextNormalizer;

import java.text.Normalizer;
import java.util.*;

/**
 * What the chatbot knows about the words of the products on sale, accents included (ChatbotService).
 *
 * The search itself runs on accent-free text, which merges words a Vietnamese buyer never confuses: "giặt" and
 * "giày" (both "giat"/"giay" one letter apart), "chải" and "chai", "đỏ" and "đồ", "quà" and "quả". When the buyer
 * typed the accents, they are used:
 *   - matching: "đỏ" only matches a product word whose marks contain those of "đỏ" (so not "đồ"); a word typed
 *     without accents, or with only some ("đien thoai"), still matches as before;
 *   - typo correction: "giặt" is never "corrected" into "giày" (ChatQuery.correct);
 *   - not on sale: the kind of product the buyer asked for is nowhere in the catalogue ("quạt điện"), or a generic
 *     head word ("máy", "tủ", "xe"...) never appears together with the word after it ("máy giặt", "tủ lạnh", "máy lọc
 *     không khí"): then nothing is shown instead of whatever shares one common word ("máy xay", "điện thoại").
 * Built from the names of the active products (product.searchText is the accent-free name).
 */
public final class ChatCatalog {

    /**
     * Generic head words: on their own they say little ("máy" xay / ảnh / giặt), the word after them is the product.
     * Accent-free; a word that is also a stop word ("bàn" = "bạn") cannot be listed.
     */
    static final Set<String> CLASSIFIERS = Set.of("may", "tu", "xe", "noi", "ao", "quan", "giay", "ghe", "den",
            "binh", "kinh", "tui", "quat", "dao");

    public static final ChatCatalog EMPTY = new ChatCatalog(List.of());

    // accent-free word -> the accented spellings found in product names
    private final Map<String, Set<String>> forms = new HashMap<>();
    // every product name as accented words, for "do these words appear together in one product"
    private final List<List<String>> products = new ArrayList<>();
    // adjacent word pairs of the names, accent-free ("tai nghe", "the thao", "giu nhiet")
    private final Set<String> bigrams = new HashSet<>();

    private ChatCatalog(List<String> names) {
        for (String name : names) {
            if (name == null) continue;
            List<String> tokens = tokens(name);
            products.add(tokens);
            for (int i = 0; i < tokens.size(); i++) {
                String t = tokens.get(i);
                forms.computeIfAbsent(TextNormalizer.normalize(t), k -> new HashSet<>()).add(t);
                if (i + 1 < tokens.size()) bigrams.add(TextNormalizer.normalize(t) + " " + TextNormalizer.normalize(tokens.get(i + 1)));
            }
        }
    }

    public boolean bigram(String a, String b) {
        return bigrams.contains(a + " " + b);
    }

    public static ChatCatalog of(List<String> productNames) {
        return new ChatCatalog(productNames);
    }

    public boolean isEmpty() {
        return products.isEmpty();
    }

    public Map<String, Set<String>> forms() {
        return Collections.unmodifiableMap(forms);
    }

    // ==================== accents ====================

    /** Lower-case NFC words of a text (letters and digits, accents kept). */
    static List<String> tokens(String text) {
        String s = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
        List<String> out = new ArrayList<>();
        for (String t : s.split("[^\\p{L}\\p{N}]+")) if (!t.isEmpty()) out.add(t);
        return out;
    }

    /** The accent marks of a word, sorted ("điện" -> circumflex, dot below, đ), position ignored ("hoà" = "hòa"). */
    static String marks(String word) {
        String d = Normalizer.normalize(word.toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        StringBuilder sb = new StringBuilder();
        for (char c : d.toCharArray()) {
            if (Character.getType(c) == Character.NON_SPACING_MARK || c == 'đ') sb.append(c);
        }
        char[] a = sb.toString().toCharArray();
        Arrays.sort(a);
        return new String(a);
    }

    /** Could `typed` be `form` written with fewer accents? Every mark typed must be in the form ("đien" ~ "điện"). */
    static boolean compatible(String typed, String form) {
        List<Character> pool = new ArrayList<>();
        for (char c : marks(form).toCharArray()) pool.add(c);
        for (char c : marks(typed).toCharArray()) {
            if (!pool.remove((Character) c)) return false;
        }
        return true;
    }

    /** accent-free word -> how the buyer typed it, for the words typed with at least one accent mark. */
    public static Map<String, String> typedAccents(String message) {
        Map<String, String> m = new HashMap<>();
        if (message == null) return m;
        for (String t : tokens(message)) {
            if (!marks(t).isEmpty()) m.putIfAbsent(TextNormalizer.normalize(t), t);
        }
        return m;
    }

    // ==================== catalogue questions ====================

    /** Does this word (accent-free, typed as `typed` or without accents when null) exist in a product name? */
    public boolean known(String word, String typed) {
        Set<String> f = forms.get(word);
        if (f == null) return false;
        return typed == null || f.stream().anyMatch(x -> compatible(typed, x));
    }

    /** Does this product name contain `word` as the buyer typed it? (the accent-free match is already done) */
    static boolean nameHas(String productName, String word, String typed) {
        if (typed == null) return true;
        for (String t : tokens(productName)) {
            if (TextNormalizer.normalize(t).equals(word) && compatible(typed, t)) return true;
        }
        return false;
    }

    /**
     * Is what the buyer asked for not on sale at all? words: the product words of the question, accent-free, in the
     * order typed (the first is the kind of product). typed: typedAccents of the message.
     */
    public boolean notSold(List<String> words, Map<String, String> typed) {
        return !words.isEmpty() && searchable(words, typed).isEmpty();
    }

    /**
     * The words to search with: the buyer's words; or, when the head word is not on sale but the rest of the question
     * names something that is ("bình giữ nhiệt" -> the "giữ nhiệt" cup), the rest; or nothing at all when it is not
     * on sale ("máy giặt", "quạt điện", "máy lọc không khí": what is left does not fully match a product).
     */
    public List<String> searchable(List<String> words, Map<String, String> typed) {
        if (words.isEmpty() || isEmpty()) return words;
        String head = words.get(0);
        if (known(head, typed.get(head)) && !compoundMissing(words, typed)) return words;
        List<String> rest = words.subList(1, words.size());
        if (rest.size() >= 2) {
            for (List<String> p : products) {
                if (rest.stream().allMatch(w -> has(p, w, typed.get(w)))) return List.copyOf(rest);
            }
        }
        return List.of();
    }

    /**
     * A common word kept as a product word when it opens a pair of the catalogue after a product word: "giày thể
     * thao" ("thể" reads "the", also "thế", a stop word), "thức ăn cho mèo". Never the first word ("có điện thoại":
     * "có" is not the "cổ" of "cổ điển").
     */
    public boolean keepStopWord(String previous, String word, String next, Map<String, String> typed) {
        if (previous == null || next == null || !bigram(word, next)) return false;
        return known(word, typed.get(word)) && known(next, typed.get(next));
    }

    /**
     * A misspelt word right after a known one, fixed with the pairs of the catalogue: "tai nge" -> "tai nghe" (one
     * edit, the pair "tai nghe" exists). Catches the short words ChatQuery.correct leaves alone.
     */
    public String fixByContext(String norm, Set<String> vocabulary, Set<String> keep, Map<String, String> typed) {
        if (isEmpty()) return norm;
        String[] w = norm.split(" ");
        for (int i = 1; i < w.length; i++) {
            String word = w[i];
            if (word.length() < 2 || vocabulary.contains(word) || keep.contains(word) || word.matches(".*\\d.*")) continue;
            if (!vocabulary.contains(w[i - 1])) continue;
            String accented = typed.get(word), best = null;
            for (String candidate : forms.keySet()) {
                if (!bigram(w[i - 1], candidate) || Math.abs(candidate.length() - word.length()) > 1) continue;
                if (ChatQuery.distance(word, candidate, 1) > 1) continue;
                if (accented != null && forms.get(candidate).stream().noneMatch(f -> compatible(accented, f))) continue;
                if (best == null || candidate.compareTo(best) < 0) best = candidate;
            }
            if (best != null) w[i] = best;
        }
        return String.join(" ", w);
    }

    /**
     * A generic head word followed by a word that never appears with it in one product: "máy giặt", "tủ lạnh",
     * "máy lọc" (only "rây lọc" on sale). A sure "not on sale": even a search by meaning must not offer look-alikes.
     * An unknown head word alone ("quà cho mẹ") is not sure: it may be a need, not a product, so that search still runs.
     */
    public boolean compoundMissing(List<String> words, Map<String, String> typed) {
        if (words.size() < 2 || isEmpty()) return false;
        String head = words.get(0), next = words.get(1);
        if (!CLASSIFIERS.contains(head)) return false;
        String th = typed.get(head), tn = typed.get(next);
        for (List<String> p : products) {
            if (has(p, head, th) && has(p, next, tn)) return false;
        }
        return true;
    }

    private static boolean has(List<String> tokens, String word, String typed) {
        for (String t : tokens) {
            if (TextNormalizer.normalize(t).equals(word) && (typed == null || compatible(typed, t))) return true;
        }
        return false;
    }
}
