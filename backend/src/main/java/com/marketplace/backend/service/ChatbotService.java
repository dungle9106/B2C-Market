package com.marketplace.backend.service;

import com.marketplace.backend.dto.response.ChatbotResponse;
import com.marketplace.backend.dto.response.ProductResponse;
import com.marketplace.backend.entity.ChatHistory;
import com.marketplace.backend.entity.Order;
import com.marketplace.backend.entity.OrderStatus;
import com.marketplace.backend.entity.Product;
import com.marketplace.backend.repository.ChatHistoryRepository;
import com.marketplace.backend.repository.OrderRepository;
import com.marketplace.backend.repository.ProductRepository;
import com.marketplace.backend.repository.UserRepository;
import com.marketplace.backend.security.CurrentUser;
import com.marketplace.backend.util.TextNormalizer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

// The RAG pipeline for the buyer-facing shopping assistant:
//   1. Retrieval: understand the question (keywords without accents, price range,
//      "where is my order", policy topics) and pull matching products / the
//      buyer's recent orders from Postgres
//   2. Augmentation: fold those, the platform's policies and the last few turns
//      of the conversation into the system prompt as "context"
//   3. Generation: call the LLM (via AIService) constrained to that context
// When no LLM is configured a rule-based answer is built from the same context,
// so the feature still works in a demo without an API key.
//
// With a model that can call tools (OpenAI, Claude) the turn goes to ShoppingAgent instead: the model chooses
// what to look up (products, the buyer's orders and vouchers, the trained recommendation model) and can act
// (add to cart, prepare a cancellation the buyer confirms). If that fails, the RAG pipeline above answers.
@Slf4j
@Service
public class ChatbotService {

    private static final int MAX_CONTEXT_PRODUCTS = 5;
    private static final int HISTORY_TURNS = 6;
    // candidates searched before the specification filter ("laptop RAM 16GB": every laptop, then the filter)
    private static final int SPEC_POOL = 40;

    private final ProductRepository productRepository;
    private final OrderRepository orderRepository;
    private final ChatHistoryRepository chatHistoryRepository;
    private final UserRepository userRepository;
    private final AIService aiService;
    private final TransactionTemplate readTx;
    private final com.marketplace.backend.service.search.SemanticSearchService semanticSearch;
    private final ShoppingAgent agent;
    private final ChatAnswerCache answerCache;
    private final com.marketplace.backend.service.spec.NluModelClient nluModel;

    public ChatbotService(ProductRepository productRepository, OrderRepository orderRepository,
                          ChatHistoryRepository chatHistoryRepository, UserRepository userRepository,
                          AIService aiService, PlatformTransactionManager txManager,
                          com.marketplace.backend.service.search.SemanticSearchService semanticSearch, ShoppingAgent agent,
                          ChatAnswerCache answerCache, com.marketplace.backend.service.spec.NluModelClient nluModel) {
        this.answerCache = answerCache;
        this.nluModel = nluModel;
        this.semanticSearch = semanticSearch;
        this.agent = agent;
        this.productRepository = productRepository;
        this.orderRepository = orderRepository;
        this.chatHistoryRepository = chatHistoryRepository;
        this.userRepository = userRepository;
        this.aiService = aiService;
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
    }

    // what the retrieval step found; built inside a short read-only transaction so the
    // (slow) LLM call below doesn't hold a database connection
    // the catalogue's words (typo correction), rebuilt every 10 minutes
    private volatile Set<String> vocabulary = Set.of();
    // the same words with their accents, from the product names (ChatCatalog)
    private volatile ChatCatalog catalog = ChatCatalog.EMPTY;
    private volatile long vocabularyAt;

    private record Context(String normalized, List<Product> products, List<ProductResponse> productCards,
                          List<Order> orders, List<ChatbotResponse.OrderRef> orderRefs,
                          String ordersText, List<ChatHistory> history, Topic topic, boolean wantsHuman, PriceRange price,
                          String notSold, com.marketplace.backend.service.spec.SpecQuery spec, boolean specMiss) {}

    public ChatbotResponse chat(String userMessage) {
        Long userId = CurrentUser.id();
        String message = userMessage.trim();

        if (agent.available()) {
            List<ChatHistory> history = readTx.execute(s -> {
                List<ChatHistory> h = new ArrayList<>(chatHistoryRepository.findTop10ByUserIdOrderByCreatedAtDesc(userId));
                Collections.reverse(h);
                return h;
            });
            ShoppingAgent.Result r = agent.run(userId, message, history, this::searchForAgent);
            if (r != null) {
                ChatHistory saved = save(userId, message, r.reply());
                return new ChatbotResponse(r.reply(), r.products(), r.orders(), r.suggestSupport(),
                        saved != null ? saved.getCreatedAt() : null, r.actions(), r.steps());
            }
        }

        Context ctx = readTx.execute(s -> retrieve(userId, message));

        String reply = null;
        if (aiService.isConfigured()) {
            String system = buildSystemPrompt(ctx);
            // same prompt + same question = same answer: from the cache (ChatAnswerCache), no paid call. Never an
            // answer about the buyer's own orders
            reply = ctx.orders().isEmpty()
                    ? answerCache.get(system, message, () -> aiService.completeOrNull(system, message))
                    : aiService.completeOrNull(system, message);
        }
        if (reply == null) reply = ruleBasedReply(ctx);   // AI off, over budget or failing: the rules answer

        ChatHistory saved = save(userId, message, reply);
        boolean couldNotHelp = ctx.products().isEmpty() && ctx.orders().isEmpty() && ctx.topic() == null;
        return new ChatbotResponse(reply, ctx.productCards(), ctx.orderRefs(),
                ctx.wantsHuman() || couldNotHelp, saved != null ? saved.getCreatedAt() : null, List.of(), List.of());
    }

    // best-effort logging of the conversation turn (also feeds the next turn's context)
    private ChatHistory save(Long userId, String message, String reply) {
        try {
            return chatHistoryRepository.save(ChatHistory.builder()
                    .user(userRepository.getReferenceById(userId))
                    .message(NotificationService.cut(message, 2000))
                    .response(NotificationService.cut(reply, 4000))
                    .build());
        } catch (Exception e) {
            log.warn("Could not save chatbot history: {}", e.getMessage());
            return null;
        }
    }

    /** The agent's search_products tool: the same keyword + meaning search as below, with an explicit price range. */
    private List<Product> searchForAgent(String query, BigDecimal min, BigDecimal max, int limit) {
        String raw = TextNormalizer.normalize(query);
        Map<String, String> typed = ChatCatalog.typedAccents(query);
        PriceRange price = min == null && max == null ? parsePrice(raw) : new PriceRange(min, max);
        // "laptop ram 16gb ssd 512gb": the specs filter, the rest is searched
        var spec = com.marketplace.backend.service.spec.SpecQuery.parse(raw);
        String q = stripPrice(understand(spec.isEmpty() ? raw : spec.rest(), typed));
        if (!spec.isEmpty()) {
            List<Product> found = findProducts(q, price, null, SPEC_POOL, false, typed);
            return spec.order(found.stream().filter(p -> spec.matches(p.getSpecs())).toList(), Product::getSpecs)
                    .stream().limit(limit).toList();
        }
        List<Product> products = findProducts(q, price, null, limit, false, typed);
        // "máy giặt" with only "máy xay" on sale: tell the model there is none rather than hand it a blender
        List<String> asked = productWords(q, typed);
        if (catalog().notSold(asked, typed) && catalog().compoundMissing(asked, typed)) return List.of();
        if (products.size() < limit) {
            Map<Long, Product> merged = new LinkedHashMap<>();
            products.forEach(p -> merged.put(p.getId(), p));
            for (Product p : semanticSearch.nearestProducts(query, limit * 2)) {
                if (merged.size() >= limit) break;
                if (p.isActive() && p.getShop().isActive() && (price == null || price.contains(p.getEffectivePrice()))) merged.putIfAbsent(p.getId(), p);
            }
            products = List.copyOf(merged.values());
        }
        return products;
    }

    /** Previous turns, oldest first, to restore the chat window. */
    public List<Map<String, Object>> history() {
        List<ChatHistory> turns = new ArrayList<>(chatHistoryRepository.findTop30ByUserIdOrderByCreatedAtDesc(CurrentUser.id()));
        Collections.reverse(turns);
        return turns.stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("message", h.getMessage());
            m.put("reply", h.getResponse());
            m.put("createdAt", h.getCreatedAt());
            return m;
        }).toList();
    }

    public void clearHistory() {
        chatHistoryRepository.deleteByUserId(CurrentUser.id());
    }

    // ==================== 1. retrieval ====================

    private Context retrieve(Long userId, String message) {
        List<ChatHistory> history = new ArrayList<>(chatHistoryRepository.findTop10ByUserIdOrderByCreatedAtDesc(userId)
                .stream().limit(HISTORY_TURNS).toList());
        Collections.reverse(history);

        // how buyers type: prices read first ("200 k"), then abbreviations, change-of-mind fillers and typos (ChatQuery)
        String raw = TextNormalizer.normalize(message);
        Map<String, String> typed = ChatCatalog.typedAccents(message);
        PriceRange price = parsePrice(raw);
        // "RAM 16GB", "pin trâu", "học lập trình": filters / ordering by specifications; the rest is searched
        var ruleSpec = com.marketplace.backend.service.spec.SpecQuery.parse(raw);
        // Shoppi's own question model, when trained and better than the rules on data it never saw (its policy):
        // the specs and the price the rules missed ("pin 5 nghìn mAh", "ram8gb rom256", "tầm 5tr5"), and the
        // category asked, to put those products first
        var nlu = nluModel.parse(message).orElse(null);
        var spec = nlu == null ? ruleSpec : ruleSpec.withModel(nlu.slots(), nlu.policy(), nlu.prefs(), nlu.prefsPolicy(), nlu.strip());
        if (nlu != null) price = joinPrice(price, nlu);
        String norm = understand(spec.isEmpty() ? raw : spec.rest(), typed);
        Topic topic = Topic.detect(norm);
        // small talk, unless the phrase is a product on sale ("bóng đá": a football, not the match results)
        java.util.function.Predicate<String> onSale = phrase -> {
            String[] w = phrase.split(" ");
            return w.length == 2 && catalog().bigram(w[0], w[1]);
        };
        boolean offTopic = ChatQuery.offTopic(raw, onSale) || ChatQuery.offTopic(norm, onSale);

        // topic phrases are not product words: "don hang dang o dau" must not match "dau goi"
        String query = Topic.strip(stripPrice(norm));
        boolean followUp = false;
        // a follow-up with no product of its own ("dưới 5 triệu thôi", "có cái nào rẻ hơn 1tr ko", "tầm 2 triệu"):
        // the product is the one of the previous message, the price is the new one
        if (topic == null && !offTopic && productWords(query).isEmpty() && !history.isEmpty()
                && (price != null || !spec.isEmpty() || ChatQuery.rewrite(query).matches(".*\\b(loai|cai nao|re hon|mau|size)\\b.*"))) {
            String previousMessage = history.get(history.size() - 1).getMessage();
            Map<String, String> previousTyped = ChatCatalog.typedAccents(previousMessage);
            String before = understand(TextNormalizer.normalize(previousMessage), previousTyped);
            String previous = Topic.strip(stripPrice(before));
            if (Topic.detect(before) == null && !productWords(previous).isEmpty()) {
                query = previous;
                typed = previousTyped;
                if (price == null) price = parsePrice(TextNormalizer.normalize(history.get(history.size() - 1).getMessage()));
                followUp = true;
            }
        }
        // "gợi ý vài món đi" (ChatQuery drops "gợi ý" so it can't match "dầu gội"): best sellers, as before
        if (!followUp && productWords(query).isEmpty() && containsAny(raw, "goi y")) query = query + " ban chay";
        List<Product> products = offTopic ? List.of()
                : findProducts(query, price, topic, spec.isEmpty() ? MAX_CONTEXT_PRODUCTS : SPEC_POOL, followUp, typed);
        boolean specMiss = false;
        if (!spec.isEmpty() && !products.isEmpty()) {
            List<Product> meet = spec.order(products.stream().filter(p -> spec.matches(p.getSpecs())).toList(), Product::getSpecs);
            if (meet.isEmpty()) {
                // none meets them all: the closest ones, said plainly (never presented as a match)
                specMiss = true;
                List<Product> closest = new ArrayList<>(spec.order(products, Product::getSpecs).stream()
                        .sorted(Comparator.comparingInt((Product p) -> spec.met(p.getSpecs())).reversed()).limit(2).toList());
                if (price != null) {
                    // within the budget nothing has the specs: also those that do, at the prices closest to the budget
                    BigDecimal target = price.max() != null ? price.max() : price.min();
                    findProducts(query, null, topic, SPEC_POOL, followUp, typed).stream()
                            .filter(p -> spec.matches(p.getSpecs()) && !closest.contains(p))
                            .sorted(Comparator.comparing((Product p) -> p.getEffectivePrice().subtract(target).abs()))
                            .limit(3).forEach(closest::add);
                }
                meet = closest;
            }
            products = meet.stream().limit(MAX_CONTEXT_PRODUCTS).toList();
        } else if (!spec.isEmpty() && products.isEmpty() && price != null && !offTopic) {
            // "laptop RAM 16GB khoảng 15 triệu" and every such laptop costs more: the closest prices, said plainly
            List<Product> any = findProducts(query, null, topic, SPEC_POOL, followUp, typed);
            List<Product> meet = any.stream().filter(p -> spec.matches(p.getSpecs())).toList();
            BigDecimal target = price.max() != null ? price.max() : price.min();
            products = (meet.isEmpty() ? any : meet).stream()
                    .sorted(Comparator.comparing((Product p) -> p.getEffectivePrice().subtract(target).abs()))
                    .limit(3).toList();
            specMiss = !products.isEmpty();
        }
        // the category the question model is sure of first ("tai nghe gaming": headphones before game controllers)
        if (nlu != null && nlu.confident() && products.size() > 1 && !specMiss) {
            Long wanted = nlu.categoryId();
            if (products.stream().anyMatch(p -> inCategory(p, wanted)))
                products = products.stream().sorted(Comparator.comparingInt((Product p) -> inCategory(p, wanted) ? 0 : 1)).toList();
        }
        // asked for a kind of product the shop does not sell ("máy giặt", "quạt điện"): said plainly, no look-alikes
        List<String> asked = productWords(query, typed);
        boolean notOnSale = !offTopic && topic == null && catalog().notSold(asked, typed);
        // no keyword matched but the model is sure of the category ("tai phone", a typo the catalogue never wrote):
        // that category's best sellers, within the price and the specs
        if (products.isEmpty() && nlu != null && nlu.confident() && !offTopic && topic == null && !notOnSale && !followUp) {
            PriceRange range = price;
            products = productRepository.findTop20ByCategory_IdAndActiveTrueOrderBySoldCountDesc(nlu.categoryId()).stream()
                    .filter(p -> p.getShop().isActive() && (range == null || range.contains(p.getEffectivePrice()))
                            && (spec.isEmpty() || spec.matches(p.getSpecs())))
                    .limit(MAX_CONTEXT_PRODUCTS).toList();
        }
        String notSold = notOnSale ? phrase(asked, typed) : null;
        // RAG, step 2: too few keyword matches ("quà cho mẹ", "đồ đi biển"): add the products closest in meaning
        // (embeddings + pgvector), still within the price range. Not when the head word says it is not on sale
        // ("máy giặt": the closest in meaning would be a blender)
        if (products.size() < MAX_CONTEXT_PRODUCTS && topic == null && !offTopic && !specMiss
                && !(notOnSale && catalog().compoundMissing(asked, typed))) {
            Map<Long, Product> merged = new LinkedHashMap<>();
            products.forEach(p -> merged.put(p.getId(), p));
            for (Product p : semanticSearch.nearestProducts(message, 10)) {
                if (merged.size() >= MAX_CONTEXT_PRODUCTS) break;
                if ((price == null || price.contains(p.getEffectivePrice())) && (spec.isEmpty() || spec.matches(p.getSpecs())))
                    merged.putIfAbsent(p.getId(), p);
            }
            products = List.copyOf(merged.values());
        }

        List<Order> orders = List.of();
        if (topic == Topic.ORDER || topic == Topic.RETURN || topic == Topic.CANCEL) {
            orders = orderRepository.findTop5ByBuyerIdOrderByCreatedAtDesc(userId);
        }
        String ordersText = describeOrders(orders);
        List<ChatbotResponse.OrderRef> refs = orders.stream()
                .map(o -> new ChatbotResponse.OrderRef(o.getId(), o.getCode(), o.getStatus().name(), o.getShop().getName()))
                .toList();

        boolean wantsHuman = containsAny(norm, "nhan vien", "gap nguoi", "tong dai", "khieu nai", "to cao", "lua dao", "ho tro truc tiep");
        if (!products.isEmpty()) notSold = null;
        return new Context(norm, products, products.stream().map(ProductResponse::from).toList(),
                orders, refs, ordersText, history, topic, wantsHuman, price, notSold, spec, specMiss);
    }

    private static boolean inCategory(Product p, Long categoryId) {
        return p.getCategory() != null && categoryId.equals(p.getCategory().getId());
    }

    /** The price range joined with the question model's, as its policy says (the rules' first for "rules+model"). */
    private static PriceRange joinPrice(PriceRange rules, com.marketplace.backend.service.spec.NluModelClient.Parse nlu) {
        BigDecimal min = nlu.slots().get("price_min"), max = nlu.slots().get("price_max");
        if ((min == null && max == null) || !nlu.uses(nlu.policy())) return rules;
        if ("rules+model".equals(nlu.policy()) && rules != null) return rules;
        return new PriceRange(min, max);
    }

    /** The product words as the buyer typed them ("máy giặt"), for the answer. */
    private static String phrase(List<String> words, Map<String, String> typed) {
        return String.join(" ", words.stream().map(w -> typed.getOrDefault(w, w)).toList());
    }

    /**
     * Abbreviations, fillers and typos fixed (ChatQuery); prices are kept as typed. typed: the words the buyer wrote
     * with accents (ChatCatalog.typedAccents), so "giặt" is not "corrected" into "giày".
     */
    private String understand(String norm, Map<String, String> typed) {
        String r = ChatQuery.rewrite(norm);
        Set<String> keep = new HashSet<>(STOPWORDS);
        for (Topic t : Topic.values()) for (String k : t.keys) keep.addAll(Arrays.asList(k.split(" ")));
        keep.addAll(List.of("khong", "duoc", "minh", "bao", "nhieu", "nhan", "vien", "khieu", "thoi", "tiet", "chuyen", "trieu"));
        Set<String> words = vocabulary();
        // the pairs of the catalogue first ("giu nhiec" -> "giu nhiet", not the "nhien" the word alone is closest to),
        // then the closest catalogue word
        String inContext = catalog.fixByContext(r, words, keep, typed);   // also "tai nge" -> "tai nghe"
        return ChatQuery.correct(inContext, words, keep, typed, catalog.forms());
    }

    private Set<String> vocabulary() {
        if (System.currentTimeMillis() - vocabularyAt > 600_000) {
            Set<String> words = new TreeSet<>();
            for (String t : productRepository.activeSearchTexts()) {
                for (String w : t.split("[^a-z0-9]+")) if (w.length() >= 2) words.add(w);
            }
            vocabulary = words;
            catalog = ChatCatalog.of(productRepository.activeProductNames());
            vocabularyAt = System.currentTimeMillis();
        }
        return vocabulary;
    }

    private ChatCatalog catalog() {
        vocabulary();
        return catalog;
    }

    private static List<String> productWords(String norm) {
        return Arrays.stream(norm.split("[^a-z0-9]+"))
                .filter(w -> !w.isBlank() && !STOPWORDS.contains(w) && !w.matches("\\d+"))
                .distinct().limit(6).toList();
    }

    /** The same, keeping a common word that opens a pair of the catalogue: "giày thể thao" keeps "the" (ChatCatalog). */
    private List<String> productWords(String norm, Map<String, String> typed) {
        String[] t = norm.split("[^a-z0-9]+");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < t.length && out.size() < 6; i++) {
            String w = t[i];
            if (w.isBlank() || w.matches("\\d+") || out.contains(w)) continue;
            if (STOPWORDS.contains(w)) {
                String previous = out.isEmpty() ? null : out.get(out.size() - 1);
                String next = i + 1 < t.length ? t[i + 1] : null;
                if (!catalog().keepStopWord(previous, w, next, typed)) continue;
            }
            out.add(w);
        }
        return out;
    }

    // common words that say nothing about *which* product is wanted (accent-free). Words whose
    // accent-free form is also a product word are kept out on purpose: "goi" (dau goi), "do" (ao do),
    // "da" (tui da), "vang" (day chuyen vang), "dau" (dau an), "hop" (hop qua)
    private static final Set<String> STOPWORDS = Set.of(
            "toi", "minh", "em", "anh", "chi", "ban", "shop", "ad", "admin", "oi", "a", "nhe", "nha", "ha", "ah", "vay", "the",
            "can", "muon", "tim", "kiem", "mua", "xem", "cho", "co", "khong", "ko", "k", "nao", "gi", "la", "va", "voi", "cua",
            "duoc", "giup", "y", "van", "gia", "re", "dat", "dep", "tot", "nhat", "loai", "mot", "cai", "chiec",
            "doi", "bo", "nhung", "cac", "hay", "di", "ve", "de", "thi", "nay", "dang", "nhu", "ra", "sao", "bao", "nhieu",
            "hang", "san", "pham", "sp", "xin", "chao", "hello", "hi", "duoi", "tren", "khoang", "tam", "nghin", "ngan", "trieu",
            "tr", "vnd", "dong", "d", "con", "khac", "them", "nua", "lam", "ai", "o", "nen", "hon", "ma", "thich",
            "phu", "ok", "oke", "uh", "roi", "chua", "gium", "dum", "lay", "chay", "moi", "don");

    /**
     * relaxed: a follow-up on an earlier subject, one matching word is enough (ChatQuery.enough). typed: the words
     * typed with accents, matched with their accents ("đỏ" is not "đồ").
     */
    private List<Product> findProducts(String norm, PriceRange price, Topic topic, int limit, boolean relaxed,
                                       Map<String, String> typed) {
        List<String> asked = productWords(norm, typed);
        // "bình giữ nhiệt": no "bình" on sale, the "giữ nhiệt" cup is searched; "máy giặt": nothing
        List<String> words = catalog().searchable(asked, typed);
        if (!asked.isEmpty() && words.isEmpty()) return List.of();

        if (words.isEmpty()) {
            // "goi y vai mon duoi 200k", "san pham ban chay": best sellers within the range
            boolean browsing = price != null || containsAny(norm, "ban chay", "goi y", "noi bat", "hot", "pho bien");
            if (!browsing || topic != null) return List.of();
            return productRepository.findTop10ByActiveTrueOrderBySoldCountDesc().stream()
                    .filter(p -> p.getShop().isActive() && (price == null || price.contains(p.getEffectivePrice())))
                    .limit(limit).toList();
        }

        // score: matched words, plus a bonus for adjacent pairs ("ao thun" beats "ao" + "thun" apart)
        List<String> pairs = new ArrayList<>();
        for (int i = 0; i + 1 < words.size(); i++) pairs.add(words.get(i) + " " + words.get(i + 1));
        // candidates: products containing an adjacent pair, then a keyword, as whole words
        Map<Long, Product> candidates = new LinkedHashMap<>();
        for (String w : pairs) {
            for (Product p : productRepository.findForChatbot("% " + w + " %", PageRequest.of(0, 40))) candidates.putIfAbsent(p.getId(), p);
        }
        for (String w : words) {
            for (Product p : productRepository.findForChatbot("% " + w + " %", PageRequest.of(0, 40))) candidates.putIfAbsent(p.getId(), p);
        }

        record Scored(Product p, int score, int matched) {}
        return candidates.values().stream()
                .filter(p -> price == null || price.contains(p.getEffectivePrice()))
                .map(p -> {
                    String text = " " + (p.getSearchText() != null ? p.getSearchText() : TextNormalizer.normalize(p.getName())) + " ";
                    int score = 0, matched = 0;
                    for (int i = 0; i < words.size(); i++) {
                        String w = words.get(i);
                        boolean hit = has(p, text, w, typed);
                        // a common word kept for its pair ("thể" of "thể thao") only counts within that pair:
                        // "giày thể thao" is not "sữa dưỡng thể"
                        if (hit && STOPWORDS.contains(w)) {
                            hit = i + 1 < words.size() && text.contains(" " + w + " " + words.get(i + 1) + " ");
                        }
                        if (hit) { score += 2; matched++; }
                    }
                    // the first word is usually the kind of product ("túi xách nữ": a bag, not anything "nữ")
                    if (has(p, text, words.get(0), typed)) score += 2;
                    for (String pair : pairs) if (text.contains(" " + pair + " ")) score += 3;
                    return new Scored(p, score, matched);
                })
                // at least half of the words: "tủ lạnh samsung" is not a Samsung phone
                .filter(s -> ChatQuery.enough(s.matched(), words.size(), relaxed))
                .sorted(Comparator.comparingInt(Scored::score).reversed()
                        .thenComparing(s -> s.p().getSoldCount(), Comparator.reverseOrder()))
                .limit(limit)
                .map(Scored::p)
                .toList();
    }

    private static boolean has(Product p, String text, String word, Map<String, String> typed) {
        return text.contains(" " + word + " ") && ChatCatalog.nameHas(p.getName(), word, typed.get(word));
    }

    // ---- price understanding: "duoi 200k", "tu 1 den 2 trieu", "tam 500 nghin" ----

    private record PriceRange(BigDecimal min, BigDecimal max) {
        boolean contains(BigDecimal v) {
            return (min == null || v.compareTo(min) >= 0) && (max == null || v.compareTo(max) <= 0);
        }

        String describe() {
            if (min != null && max != null) return "từ " + NotificationService.vnd(min) + " đến " + NotificationService.vnd(max);
            if (max != null) return "dưới " + NotificationService.vnd(max);
            return "từ " + NotificationService.vnd(min);
        }
    }

    // "1.500.000" (thousands separators) or "1,5" / "1.5" (decimals, with a unit)
    private static final String AMOUNT = "(\\d{1,3}(?:[.,]\\d{3})+|\\d+(?:[.,]\\d+)?)\\s*(trieu|nghin|ngan|tr|cu|k)?\\b";   // longest unit first: "5 trieu" must not leave "ieu"
    private static final Pattern BETWEEN = Pattern.compile("(?:tu|khoang)\\s*" + AMOUNT + "\\s*(?:den|toi|-)\\s*" + AMOUNT);
    private static final Pattern MAX = Pattern.compile("(?:duoi|nho hon|it hon|khong qua|toi da|re hon|<)\\s*" + AMOUNT);
    private static final Pattern MIN = Pattern.compile("(?:tren|lon hon|nhieu hon|it nhat|toi thieu|>)\\s*" + AMOUNT);
    private static final Pattern AROUND = Pattern.compile("(?:tam|khoang|gia)\\s*" + AMOUNT);

    private static PriceRange parsePrice(String norm) {
        Matcher m = BETWEEN.matcher(norm);
        if (m.find()) {
            // "tu 1 den 2 trieu": the unit written once applies to both numbers
            String unit = m.group(4) != null ? m.group(4) : m.group(2);
            return new PriceRange(amount(m.group(1), m.group(2) != null ? m.group(2) : unit), amount(m.group(3), unit));
        }
        BigDecimal max = null, min = null;
        if ((m = MAX.matcher(norm)).find()) max = amount(m.group(1), m.group(2));
        if ((m = MIN.matcher(norm)).find()) min = amount(m.group(1), m.group(2));
        if (max != null || min != null) return new PriceRange(min, max);
        if ((m = AROUND.matcher(norm)).find() && m.group(2) != null) {
            BigDecimal mid = amount(m.group(1), m.group(2));
            return new PriceRange(mid.multiply(BigDecimal.valueOf(0.7)), mid.multiply(BigDecimal.valueOf(1.3)));
        }
        return null;
    }

    private static BigDecimal amount(String number, String unit) {
        // "2.000.000" is grouped even with a unit typed after it ("dưới 2.000.000 k" threw NumberFormatException)
        boolean grouped = number.matches("\\d{1,3}([.,]\\d{3}){2,}") || (unit == null && number.matches("\\d{1,3}([.,]\\d{3})+"));
        BigDecimal n = new BigDecimal(grouped ? number.replaceAll("[.,]", "") : number.replace(',', '.'));
        if (unit == null || grouped) {
            // a bare "duoi 200" almost always means thousands of VND
            return n.compareTo(BigDecimal.valueOf(1000)) < 0 ? n.multiply(BigDecimal.valueOf(1000)) : n;
        }
        return switch (unit) {
            case "tr", "trieu", "cu" -> n.multiply(BigDecimal.valueOf(1_000_000));
            default -> n.multiply(BigDecimal.valueOf(1000));
        };
    }

    private static String stripPrice(String norm) {
        for (Pattern p : List.of(BETWEEN, MAX, MIN, AROUND)) norm = p.matcher(norm).replaceAll(" ");
        return norm;
    }

    // ---- topics the platform's policies answer ----

    private enum Topic {
        ORDER("don hang", "don cua", "ma don", "van don", "giao chua", "bao gio nhan", "khi nao nhan", "dang o dau", "trang thai don", "theo doi don", "giao den dau",
                "don gan nhat", "don moi nhat", "kiem tra don", "don cua minh", "don cua toi"),
        CANCEL("huy don", "huy dat", "muon huy"),
        RETURN("tra hang", "hoan tien", "doi hang", "doi tra", "bi loi", "hang loi", "giao sai", "thieu hang"),
        SHIPPING("phi ship", "van chuyen", "giao hang", "freeship", "mien phi van chuyen", "phi giao", "hoa toc", "bao lau"),
        PAYMENT("thanh toan", "tra tien", "cod", "chuyen khoan", "the tin dung", "momo", "zalopay", "vnpay", "vi dien tu"),
        VOUCHER("voucher", "ma giam", "khuyen mai", "giam gia", "coupon", "flash sale"),
        ACCOUNT("tai khoan", "dang nhap", "mat khau", "dang ky", "ban hang", "mo shop", "nguoi ban"),
        // how to buy: last, so "hướng dẫn thanh toán" stays PAYMENT and "hủy đặt hàng" stays CANCEL
        GUIDE("dat hang", "mua hang", "dat mua", "cach mua", "cach dat", "mua nhu the nao", "mua the nao", "mua sao",
                "lam sao de mua", "lam sao mua", "quy trinh mua", "quy trinh dat", "them vao gio", "gio hang", "huong dan");

        private final String[] keys;

        Topic(String... keys) { this.keys = keys; }

        static Topic detect(String norm) {
            for (Topic t : values()) if (containsAny(norm, t.keys)) return t;
            return null;
        }

        static String strip(String norm) {
            String s = " " + norm.replaceAll("[^a-z0-9]+", " ") + " "; // "o dau?" -> "o dau"
            for (Topic t : values()) for (String k : t.keys) s = s.replace(" " + k + " ", " ");
            return s.trim();
        }
    }

    // Shoppi's rules, given to the LLM as ground truth (and used for the rule-based answers)
    static final Map<Topic, String> POLICY = new EnumMap<>(Map.of(
            Topic.SHIPPING, "Vận chuyển: Shoppi hợp tác với GHN, GHTK, J&T Express, Viettel Post. Có 3 gói: Tiết kiệm, Nhanh, "
                    + "Hỏa tốc (Hỏa tốc chỉ khi shop và người nhận cùng tỉnh). Phí ship tính theo cùng tỉnh/khác tỉnh. "
                    + "Sản phẩm có nhãn Freeship được miễn phí vận chuyển tối đa bằng phí gói Tiết kiệm; ngoài ra có voucher giảm phí ship.",
            Topic.PAYMENT, "Thanh toán: COD (trả tiền khi nhận hàng), ví ShoppiPay (trừ số dư, nạp ví qua VNPay), cổng VNPay "
                    + "(thẻ ATM, QR, thẻ quốc tế), ví điện tử (MoMo, ZaloPay), thẻ Visa/Mastercard/JCB, chuyển khoản ngân hàng. Đơn thanh toán online phải hoàn tất trong 15 phút, quá hạn đơn tự hủy.",
            Topic.CANCEL, "Hủy đơn: người mua tự hủy được khi đơn đang Chờ thanh toán, Chờ xác nhận hoặc Chờ lấy hàng "
                    + "(vào Đơn hàng của tôi > chọn đơn > Hủy đơn). Khi shop đã giao cho đơn vị vận chuyển thì không hủy được nữa. "
                    + "Đơn đã thanh toán online sẽ được hoàn tiền, voucher được trả lại.",
            Topic.RETURN, "Trả hàng/Hoàn tiền: yêu cầu trong thời hạn đổi trả của sản phẩm (ghi trên trang sản phẩm), tính từ lúc giao thành công. "
                    + "Vào chi tiết đơn hàng > Trả hàng/Hoàn tiền, chọn sản phẩm, lý do và tải ảnh/video bằng chứng. "
                    + "Shop đồng ý thì hoàn tiền; nếu shop từ chối, người mua có thể Khiếu nại để Shoppi phân xử.",
            Topic.VOUCHER, "Voucher: có voucher của từng shop và Shoppi Voucher dùng cho toàn sàn; loại giảm %, giảm tiền hoặc giảm phí ship, "
                    + "có điều kiện đơn tối thiểu và hạn dùng. Chọn voucher ở bước Thanh toán. Thông báo khuyến mãi mới nằm ở chuông Thông báo.",
            Topic.ACCOUNT, "Tài khoản: đăng ký bằng email hoặc đăng nhập Google. Muốn bán hàng thì vào \"Trở Thành Người Bán\" để mở shop. "
                    + "Vấn đề tài khoản khác hãy gửi yêu cầu ở Trung tâm hỗ trợ.",
            Topic.GUIDE, "Cách mua hàng trên Shoppi: (1) tìm sản phẩm bằng ô tìm kiếm, danh mục hoặc tìm bằng ảnh; "
                    + "(2) mở sản phẩm, chọn phân loại (màu, size...) và số lượng; (3) bấm \"Thêm Vào Giỏ Hàng\" hoặc \"Mua ngay\"; "
                    + "(4) vào Giỏ hàng, tick các sản phẩm muốn mua rồi bấm \"Mua Hàng\"; (5) ở trang Thanh toán chọn địa chỉ nhận, "
                    + "gói vận chuyển, voucher và phương thức thanh toán (COD, ví ShoppiPay, VNPay...), rồi bấm \"Đặt hàng\"; "
                    + "(6) theo dõi đơn ở mục Đơn hàng của tôi. Cần đăng nhập trước khi đặt hàng.",
            Topic.ORDER, "Đơn hàng: xem ở mục Đơn hàng của tôi; chi tiết đơn có tiến trình và hành trình vận chuyển (mã vận đơn khi shop đã giao cho ĐVVC). "
                    + "Có thể nhắn tin cho shop bằng nút Chat với Shop."));

    // ==================== 2. augmentation ====================

    private String buildSystemPrompt(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("Bạn là trợ lý tư vấn mua sắm của Shoppi, một sàn thương mại điện tử đa người bán.\n");
        sb.append("QUY TẮC BẮT BUỘC:\n");
        sb.append("- Chỉ tư vấn sản phẩm có trong mục SẢN PHẨM bên dưới; KHÔNG bịa tên, giá, tính năng hay tồn kho.\n");
        sb.append("- Câu hỏi về đơn hàng chỉ trả lời dựa trên mục ĐƠN HÀNG CỦA KHÁCH; về quy định dựa trên mục CHÍNH SÁCH.\n");
        sb.append("- Nếu không có thông tin phù hợp, nói rõ và gợi ý khách mô tả cụ thể hơn (loại hàng, khoảng giá), "
                + "nhắn tin cho shop, hoặc gửi yêu cầu ở Trung tâm hỗ trợ.\n");
        sb.append("- Trả lời ngắn gọn (tối đa khoảng 120 từ), thân thiện, bằng tiếng Việt có dấu. Có thể gạch đầu dòng. "
                + "Khi nhắc sản phẩm, ghi đúng tên và giá. Thẻ sản phẩm sẽ được hiển thị bên dưới câu trả lời.\n\n");

        sb.append("CHÍNH SÁCH SHOPPI:\n");
        POLICY.values().forEach(p -> sb.append("- ").append(p).append("\n"));
        sb.append("\n");

        if (ctx.spec() != null && !ctx.spec().isEmpty()) {
            sb.append(ctx.specMiss()
                    ? "LƯU Ý: KHÔNG có sản phẩm nào đáp ứng đủ yêu cầu (" + ctx.spec().describe() + "). Các sản phẩm dưới đây chỉ là lựa chọn gần nhất: nói rõ điều này với khách.\n"
                    : "Khách yêu cầu: " + ctx.spec().describe() + ". Các sản phẩm dưới đây đã được lọc theo thông số kỹ thuật thật.\n");
        }
        if (ctx.products().isEmpty()) {
            sb.append("SẢN PHẨM: không tìm thấy sản phẩm nào phù hợp với câu hỏi này.\n");
        } else {
            sb.append("SẢN PHẨM liên quan tìm được:\n");
            int i = 1;
            for (Product p : ctx.products()) {
                sb.append(i++).append(". ").append(p.getName())
                        .append(" - Giá: ").append(NotificationService.vnd(p.getEffectivePrice()))
                        .append(p.isFlashSaleActive() ? " (đang Flash Sale)" : "")
                        .append(" - Đã bán: ").append(p.getSoldCount())
                        .append(p.getRatingAvg() != null && p.getRatingCount() != null && p.getRatingCount() > 0
                                ? " - Đánh giá: " + String.format("%.1f", p.getRatingAvg()) + "/5" : "")
                        .append(p.getStock() != null && p.getStock() <= 0 ? " - HẾT HÀNG" : "")
                        .append(p.isFreeShipping() ? " - Freeship" : "")
                        .append(p.getSpecs() != null && !p.getSpecs().isEmpty()
                                ? " - Thông số: " + com.marketplace.backend.service.spec.SpecCatalog.summary(p.getSpecs(), 6) : "")
                        .append(" - Shop: ").append(p.getShop().getName())
                        .append(p.getShop().getProvince() != null ? " (" + p.getShop().getProvince() + ")" : "")
                        .append(" - Mô tả: ").append(shorten(p.getDescription()))
                        .append("\n");
            }
        }
        if (!ctx.ordersText().isEmpty()) {
            sb.append("\nĐƠN HÀNG CỦA KHÁCH (mới nhất trước):\n").append(ctx.ordersText());
        }
        if (!ctx.history().isEmpty()) {
            sb.append("\nLỊCH SỬ HỘI THOẠI GẦN ĐÂY (để hiểu các câu hỏi nối tiếp):\n");
            for (ChatHistory h : ctx.history()) {
                sb.append("Khách: ").append(shorten(h.getMessage())).append("\n");
                sb.append("Trợ lý: ").append(shorten(h.getResponse())).append("\n");
            }
        }
        return sb.toString();
    }

    private String describeOrders(List<Order> orders) {
        StringBuilder sb = new StringBuilder();
        DateTimeFormatter f = DateTimeFormatter.ofPattern("dd/MM/yyyy");
        for (Order o : orders) {
            sb.append("- ").append(o.getCode())
                    .append(" | Shop: ").append(o.getShop().getName())
                    .append(" | ").append(o.getItems().stream().map(i -> i.getProductNameSnapshot() + " x" + i.getQuantity())
                            .collect(Collectors.joining(", ")))
                    .append(" | Trạng thái: ").append(statusName(o.getStatus()))
                    .append(" | Tổng: ").append(NotificationService.vnd(o.getTotal()))
                    .append(" | Đặt ngày ").append(o.getCreatedAt().format(f));
            if (o.getTrackingNumber() != null) sb.append(" | Mã vận đơn: ").append(o.getTrackingNumber());
            if (o.getStatus() != OrderStatus.DELIVERED && o.getEstimatedDeliveryTo() != null) {
                sb.append(" | Dự kiến giao trước ").append(o.getEstimatedDeliveryTo().format(f));
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    // ==================== fallback without an LLM ====================

    private String ruleBasedReply(Context ctx) {
        StringBuilder sb = new StringBuilder();
        if (!ctx.orders().isEmpty()) {
            sb.append("Đây là các đơn hàng gần đây của bạn:\n");
            for (Order o : ctx.orders()) {
                sb.append("• ").append(o.getCode()).append(" (").append(o.getShop().getName()).append("): ")
                        .append(statusName(o.getStatus()));
                if (o.getTrackingNumber() != null) sb.append(" – mã vận đơn ").append(o.getTrackingNumber());
                sb.append("\n");
            }
        }
        if (ctx.topic() != null && ctx.topic() != Topic.ORDER) {
            if (!sb.isEmpty()) sb.append("\n");
            sb.append(POLICY.get(ctx.topic())).append("\n");
        } else if (ctx.topic() == Topic.ORDER && ctx.orders().isEmpty()) {
            sb.append("Bạn chưa có đơn hàng nào. ").append(POLICY.get(Topic.ORDER)).append("\n");
        }
        if (!ctx.products().isEmpty()) {
            if (!sb.isEmpty()) sb.append("\n");
            PriceRange price = ctx.price();
            boolean withSpecs = ctx.spec() != null && !ctx.spec().isEmpty();
            if (ctx.specMiss()) {
                sb.append("Hiện chưa có sản phẩm nào đáp ứng đủ yêu cầu (").append(ctx.spec().describe())
                        .append(price != null ? ", giá " + price.describe() : "").append("). Các lựa chọn gần nhất:\n");
            } else {
                sb.append("Mình tìm được ").append(ctx.products().size()).append(" sản phẩm phù hợp")
                        .append(withSpecs ? " (" + ctx.spec().describe() + ")" : "")
                        .append(price != null ? " (giá " + price.describe() + ")" : "").append(":\n");
            }
            for (Product p : ctx.products()) {
                String specs = withSpecs ? com.marketplace.backend.service.spec.SpecCatalog.summary(p.getSpecs(), 4) : "";
                sb.append("• ").append(p.getName()).append(" – ").append(NotificationService.vnd(p.getEffectivePrice()))
                        .append(specs.isEmpty() ? "" : " · " + specs)
                        .append(" (").append(p.getShop().getName()).append(")\n");
            }
            sb.append("Bấm vào thẻ sản phẩm bên dưới để xem chi tiết nhé!");
        }
        if (sb.isEmpty() && ctx.notSold() != null) {
            return "Hiện Shoppi chưa có sản phẩm \"" + ctx.notSold() + "\" đang bán. Bạn thử tìm loại hàng khác, "
                    + "hoặc bật thông báo khi có hàng mới trong mục yêu thích. Nếu cần người hỗ trợ trực tiếp, "
                    + "bạn có thể gửi yêu cầu tại Trung tâm hỗ trợ.";
        }
        if (sb.isEmpty()) {
            return "Mình chưa tìm thấy thông tin phù hợp. Bạn thử mô tả cụ thể hơn, ví dụ: \"áo thun nam dưới 200k\", "
                    + "\"phí ship thế nào\", \"cách đặt hàng\", \"đơn hàng của tôi đang ở đâu\". Nếu cần người hỗ trợ trực tiếp, "
                    + "bạn có thể gửi yêu cầu tại Trung tâm hỗ trợ.";
        }
        return sb.toString().trim();
    }

    // ==================== helpers ====================

    static String statusName(OrderStatus s) {
        return switch (s) {
            case AWAITING_PAYMENT -> "Chờ thanh toán";
            case PENDING -> "Chờ xác nhận";
            case CONFIRMED -> "Chờ lấy hàng (shop đang chuẩn bị)";
            case SHIPPING -> "Đang giao";
            case DELIVERED -> "Đã giao";
            case CANCELLED -> "Đã hủy";
            case RETURN_REQUESTED -> "Đang yêu cầu trả hàng/hoàn tiền";
            case REFUNDED -> "Đã hoàn tiền";
        };
    }

    private static boolean containsAny(String text, String... needles) {
        for (String n : needles) if (text.contains(n)) return true;
        return false;
    }

    private String shorten(String text) {
        if (text == null) return "";
        return text.length() > 150 ? text.substring(0, 150) + "..." : text;
    }
}
