package com.marketplace.backend.service;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Accents the buyer typed are used: "giặt" is not "giày", "chải" is not "chai" (ChatCatalog, ChatQuery.correct). */
class ChatCatalogTest {

    private static final ChatCatalog CATALOG = ChatCatalog.of(List.of(
            "Máy xay sinh tố đa năng 1.5 lít", "Máy xay cầm tay 3 trong 1", "Rây lọc inox lưới mịn",
            "Giày thể thao Puma Future Rider", "Khăn giấy rút hộp 3 lớp", "Nước ép trái cây nguyên chất chai 1 lít",
            "Điện thoại Samsung Galaxy S10", "Bếp điện đơn mặt kính cảm ứng", "Kính mát cổ điển", "Giày nữ màu đỏ",
            "Đồ chơi xếp hình", "Quả bóng đá số 5", "Chảo chống dính đáy từ 26cm"));

    private static List<String> words(String... w) {
        return List.of(w);
    }

    @Test
    void marksIgnoreWhereTheToneIsWritten() {
        assertEquals(ChatCatalog.marks("hoà"), ChatCatalog.marks("hòa"));
        assertTrue(ChatCatalog.compatible("đien", "điện"), "some accents left out still matches");
        assertTrue(ChatCatalog.compatible("dien", "điện"));
        assertFalse(ChatCatalog.compatible("giặt", "giày"));
        assertFalse(ChatCatalog.compatible("chải", "chai"));
        assertFalse(ChatCatalog.compatible("đỏ", "đồ"));
        assertFalse(ChatCatalog.compatible("quà", "quả"));
    }

    @Test
    void typedAccentsKeepsOnlyAccentedWords() {
        Map<String, String> t = ChatCatalog.typedAccents("Có bán MÁY giặt ko");
        assertEquals("máy", t.get("may"));
        assertEquals("giặt", t.get("giat"));
        assertFalse(t.containsKey("ko"));
    }

    @Test
    void aKindOfProductNotOnSaleIsRecognised() {
        // "máy giặt": only blenders are "máy"
        assertTrue(CATALOG.notSold(words("may", "giat"), ChatCatalog.typedAccents("máy giặt")));
        assertTrue(CATALOG.compoundMissing(words("may", "giat"), Map.of()), "also typed without accents");
        // "máy lọc không khí": "lọc" exists, but only in "rây lọc"
        assertTrue(CATALOG.compoundMissing(words("may", "loc", "khi"), ChatCatalog.typedAccents("máy lọc không khí")));
        // "quạt điện": no fan at all, whatever "điện" matches
        assertTrue(CATALOG.notSold(words("quat", "dien"), ChatCatalog.typedAccents("quạt điện")));
        // "quà cho mẹ": "quà" is not the "quả" of a football, nothing matches by keyword, but it is a need, not a
        // product: not a sure "not on sale", the search by meaning still runs
        assertTrue(CATALOG.notSold(words("qua", "me"), ChatCatalog.typedAccents("quà mẹ")));
        assertFalse(CATALOG.compoundMissing(words("qua", "me"), ChatCatalog.typedAccents("quà mẹ")));
        // "bàn chải": "chải" is not the "chai" of a bottle
        assertTrue(CATALOG.notSold(words("chai", "danh", "rang"), ChatCatalog.typedAccents("chải đánh răng")));
    }

    @Test
    void productsOnSaleAreNotBlocked() {
        assertFalse(CATALOG.notSold(words("may", "xay"), ChatCatalog.typedAccents("máy xay")));
        assertFalse(CATALOG.notSold(words("giay", "do"), ChatCatalog.typedAccents("giày đỏ")), "words anywhere in the name");
        assertFalse(CATALOG.notSold(words("kinh", "mat", "chong", "uv"), Map.of()));
        assertFalse(CATALOG.notSold(words("dien", "thoai", "samsung"), ChatCatalog.typedAccents("đien thoai samsung")),
                "partly accented");
        assertFalse(CATALOG.notSold(words("chao"), ChatCatalog.typedAccents("chảo")));
        assertFalse(CATALOG.notSold(words(), Map.of()));
        assertFalse(ChatCatalog.EMPTY.notSold(words("may", "giat"), Map.of()), "no catalogue loaded: never blocks");
    }

    @Test
    void productNameMatchUsesTheTypedAccents() {
        assertTrue(ChatCatalog.nameHas("Giày nữ màu đỏ", "do", "đỏ"));
        assertFalse(ChatCatalog.nameHas("Đồ chơi xếp hình", "do", "đỏ"));
        assertTrue(ChatCatalog.nameHas("Đồ chơi xếp hình", "do", null), "typed without accents: as before");
    }

    private static final ChatCatalog SHOP = ChatCatalog.of(List.of(
            "Cốc nhôm đen giữ nhiệt", "Hộp cơm giữ nhiệt 3 tầng", "Tai nghe không dây Beats Flex",
            "Giày thể thao Puma Future Rider", "Giày nữ màu vàng ánh kim", "Thức ăn hạt cho mèo vị cá biển",
            "Máy xay cầm tay 3 trong 1", "Rây lọc inox lưới mịn", "Kính mát cổ điển", "Điện thoại Oppo A57"));

    @Test
    void theRestOfTheQuestionIsSearchedWhenOnlyTheHeadIsMissing() {
        // no "bình" on sale, but "giữ nhiệt" fully names products: those are offered
        assertEquals(words("giu", "nhiet"), SHOP.searchable(words("binh", "giu", "nhiet"), ChatCatalog.typedAccents("bình giữ nhiệt")));
        // "máy lọc không khí": the rest does not fully match anything -> nothing
        assertEquals(List.of(), SHOP.searchable(words("may", "loc", "khi"), Map.of()));
        // "quạt điện": one word left is too little to go on
        assertEquals(List.of(), SHOP.searchable(words("quat", "dien"), ChatCatalog.typedAccents("quạt điện")));
        assertEquals(words("may", "xay"), SHOP.searchable(words("may", "xay"), Map.of()));
    }

    @Test
    void aCommonWordOpeningACataloguePairIsKept() {
        assertTrue(SHOP.keepStopWord("giay", "the", "thao", Map.of()), "giày thể thao");
        assertTrue(SHOP.keepStopWord("an", "cho", "meo", Map.of()), "thức ăn cho mèo");
        assertFalse(SHOP.keepStopWord(null, "co", "dien", ChatCatalog.typedAccents("có điện thoại")), "never the first word");
        assertFalse(SHOP.keepStopWord("mua", "co", "dien", ChatCatalog.typedAccents("mua có điện")), "có is not cổ");
        assertFalse(SHOP.keepStopWord("nhu", "the", "nao", Map.of()), "no such pair on sale");
    }

    @Test
    void aMisspeltWordAfterAKnownOneIsFixedFromThePairs() {
        Set<String> vocabulary = new TreeSet<>(SHOP.forms().keySet());
        assertEquals("tai nghe bluetooth", SHOP.fixByContext("tai nge bluetooth", vocabulary, Set.of(), Map.of()));
        assertEquals("may giat", SHOP.fixByContext("may giat", vocabulary, Set.of(), ChatCatalog.typedAccents("máy giặt")),
                "no pair 'máy ...' one edit from giặt");
        assertEquals("ban tai nge", SHOP.fixByContext("ban tai nge", vocabulary, Set.of("nge"), Map.of()), "kept words stay");
    }

    @Test
    void smallTalkPhraseThatIsAProductOnSaleIsNotSmallTalk() {
        ChatCatalog shop = ChatCatalog.of(List.of("Quả bóng đá số 5"));
        java.util.function.Predicate<String> onSale = ph -> {
            String[] w = ph.split(" ");
            return w.length == 2 && shop.bigram(w[0], w[1]);
        };
        assertFalse(ChatQuery.offTopic("bong da", onSale), "a football is sold");
        assertTrue(ChatQuery.offTopic("ket qua bong da hom nay", onSale), "match results are still small talk");
        assertTrue(ChatQuery.offTopic("bong da"), "without a catalogue: as before");
    }

    @Test
    void typoCorrectionRespectsTypedAccents() {
        Set<String> vocabulary = new TreeSet<>(List.of("giay", "xay", "chong", "dinh", "samsung", "chao"));
        Map<String, Set<String>> forms = CATALOG.forms();
        Set<String> keep = Set.of();
        assertEquals("may giat", ChatQuery.correct("may giat", vocabulary, keep,
                ChatCatalog.typedAccents("máy giặt"), forms), "giặt is a real word, not a typo of giày");
        assertEquals("chao chong dinh", ChatQuery.correct("chao chog dinh", vocabulary, keep,
                ChatCatalog.typedAccents("chảo chốg dính"), forms), "a real typo is still fixed");
        assertEquals("samsung", ChatQuery.correct("samsug", vocabulary, keep, Map.of(), forms));
    }
}
