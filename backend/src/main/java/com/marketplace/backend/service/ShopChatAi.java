package com.marketplace.backend.service;

import com.marketplace.backend.entity.*;
import com.marketplace.backend.realtime.RealtimeEvent;
import com.marketplace.backend.repository.ChatMessageRepository;
import com.marketplace.backend.repository.ConversationRepository;
import com.marketplace.backend.repository.OrderRepository;
import com.marketplace.backend.repository.ProductRepository;
import com.marketplace.backend.util.TextNormalizer;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The shop's AI assistant in "Chat với Shop": when the seller turned it on, it answers the buyer's messages from the
 * shop's own data (products, stock, policies, the buyer's orders) and hands the thread to the seller when the buyer
 * asks for a person ("Gặp người bán") or the question needs one. A person answering pauses it in that thread.
 *
 * The answer is written after the buyer's message is saved, on a small worker pool, so sending never waits for the LLM.
 */
@Slf4j
@Component
public class ShopChatAi {

    /** A person from the shop answered: the assistant leaves the thread to them for a while. */
    static final int PAUSE_AFTER_SELLER_HOURS = 2;
    /** The buyer asked for a person, or the assistant handed over. */
    static final int PAUSE_AFTER_HANDOFF_HOURS = 24;
    /** Messages typed in a burst are answered together: wait this long for the next one. */
    static final long SETTLE_MS = 1500;

    static final String HANDOFF_TEXT = "Mình đã báo người bán, shop sẽ trả lời bạn trực tiếp trong thời gian sớm nhất nhé! "
            + "Trong lúc chờ, bạn cứ để lại câu hỏi tại đây.";

    private final ConversationRepository conversations;
    private final ChatMessageRepository messages;
    private final OrderRepository orders;
    private final ProductRepository products;
    private final ReplySuggestService replies;
    private final NotificationService notifications;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final ExecutorService workers = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "shop-chat-ai");
        t.setDaemon(true);
        return t;
    });

    public ShopChatAi(ConversationRepository conversations, ChatMessageRepository messages, OrderRepository orders,
                      ProductRepository products, ReplySuggestService replies, NotificationService notifications, ApplicationEventPublisher events,
                      PlatformTransactionManager txManager) {
        this.conversations = conversations;
        this.messages = messages;
        this.orders = orders;
        this.products = products;
        this.replies = replies;
        this.notifications = notifications;
        this.events = events;
        this.tx = new TransactionTemplate(txManager);
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }

    // ==================== when ====================

    /** Does the assistant answer in this thread now (shop switched it on, within its mode, no person in charge)? */
    public static boolean active(Conversation c, LocalDateTime now) {
        Shop shop = c.getShop();
        if (shop == null || !shop.isChatAiEnabled() || !shop.isActive()) return false;
        if (c.getAiPausedUntil() != null && c.getAiPausedUntil().isAfter(now)) return false;
        return !"AWAY".equals(shop.getChatAiMode()) || !CustomerCareService.withinHours(shop, now.toLocalTime());
    }

    private static final List<String> HUMAN = List.of(
            "gap nguoi ban", "gap chu shop", "gap shop", "gap nhan vien", "gap nguoi that", "gap admin", "gap tu van",
            "noi chuyen voi nguoi", "nguoi that", "nhan vien tu van", "nhan vien shop", "lien he nguoi ban", "lien he chu shop",
            "lien he shop", "chu shop dau", "cho gap", "khong muon noi chuyen voi bot", "khong phai bot", "tu van vien", "nguoi ban oi");

    /** "cho mình gặp người bán", "nói chuyện với người thật", "liên hệ shop"... */
    public static boolean wantsHuman(String text) {
        if (text == null) return false;
        String q = " " + TextNormalizer.normalize(text).replaceAll("[^a-z0-9]+", " ").trim() + " ";
        for (String k : HUMAN) if (q.contains(" " + k + " ") || q.contains(" " + k)) return true;
        return false;
    }

    private static final List<String> GREETINGS = List.of("chao", "xin chao", "hi", "hello", "alo", "shop oi", "chao shop", "hey", "ad oi", "a lo");

    static boolean greeting(String text) {
        String q = TextNormalizer.normalize(text == null ? "" : text).replaceAll("[^a-z0-9]+", " ").trim();
        return q.length() <= 20 && GREETINGS.stream().anyMatch(g -> q.equals(g) || q.startsWith(g + " "));
    }

    // ==================== hand over to the seller ====================

    /** The buyer asked for a person (button or words): the assistant steps back, the seller is told. In the caller's transaction. */
    public void requestHuman(Conversation c) {
        LocalDateTime now = LocalDateTime.now();
        boolean already = c.isHumanRequested();
        c.setHumanRequested(true);
        c.setAiPausedUntil(now.plusHours(PAUSE_AFTER_HANDOFF_HOURS));
        if (!already) {
            notifications.notifyCollapsed(c.getShop().getSeller().getId(), NotificationType.MESSAGE,
                    "Khách muốn gặp người bán: " + c.getBuyer().getFullName(),
                    "Trợ lý AI đã chuyển cuộc trò chuyện cho bạn, hãy trả lời khách sớm nhé", "/seller/chat?c=" + c.getId());
            say(c, HANDOFF_TEXT);
        }
    }

    /** A person from the shop wrote: the thread is theirs for a while, the "wants a person" flag is settled. */
    public static void sellerAnswered(Conversation c) {
        c.setHumanRequested(false);
        if (c.getShop().isChatAiEnabled()) c.setAiPausedUntil(LocalDateTime.now().plusHours(PAUSE_AFTER_SELLER_HOURS));
    }

    // ==================== answering ====================

    /** After the buyer's message is committed: answer it (or the burst it ends) in the background. */
    public void answerLater(Long conversationId, Long buyerMessageId) {
        Runnable job = () -> workers.submit(() -> {
            try {
                Thread.sleep(SETTLE_MS);
                tx.executeWithoutResult(s -> answer(conversationId, buyerMessageId));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                log.warn("Shop AI assistant failed for conversation {}: {}", conversationId, e.getMessage());
            }
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    job.run();
                }
            });
        } else {
            job.run();
        }
    }

    void answer(Long conversationId, Long buyerMessageId) {
        Conversation c = conversations.findById(conversationId).orElse(null);
        if (c == null || !active(c, LocalDateTime.now())) return;
        List<ChatMessage> recent = messages.findByConversationIdOrderByIdDesc(c.getId(), PageRequest.of(0, 14));
        if (recent.isEmpty()) return;
        ChatMessage latest = recent.get(0);
        // a newer buyer message is answered by its own job; a shop message (person or assistant) settled it already
        if (!latest.getId().equals(buyerMessageId) || latest.getSenderSide() != ChatSide.BUYER) return;

        // the question: every buyer message since the shop last spoke (person or assistant)
        List<String> pending = new ArrayList<>();
        for (ChatMessage m : recent) {
            if (m.getSenderSide() == ChatSide.SHOP) break;
            if (m.getContent() != null && !m.getContent().isBlank()) pending.add(0, m.getContent().trim());
        }
        if (pending.isEmpty()) return;   // only a picture or a card: the seller looks at it
        String question = String.join(". ", pending);
        List<String> history = new ArrayList<>();
        for (int i = recent.size() - 1; i >= 0; i--) {
            ChatMessage m = recent.get(i);
            if (m.getContent() != null && !m.getContent().isBlank())
                history.add((m.getSenderSide() == ChatSide.SHOP ? "Shop: " : "Khách: ") + m.getContent().trim());
        }
        Product product = messages.findFirstByConversationIdAndProductIsNotNullOrderByIdDesc(c.getId()).map(ChatMessage::getProduct).orElse(null);
        Order order = recent.stream().map(ChatMessage::getOrder).filter(Objects::nonNull).findFirst()
                .orElseGet(() -> orders.findByBuyerIdAndShopIdOrderByCreatedAtDesc(c.getBuyer().getId(), c.getShop().getId()).stream().findFirst().orElse(null));

        if (greeting(question)) {
            say(c, "Chào " + c.getBuyer().getFullName() + "! Mình là trợ lý AI của " + c.getShop().getName()
                    + ". Bạn cần hỏi về sản phẩm, tồn kho, giao hàng hay đổi trả cứ nhắn mình nhé. Muốn trao đổi trực tiếp với người bán, bạn bấm \"Gặp người bán\".");
            return;
        }
        // no product sent in the thread: find the shop's products the question names ("áo thun còn size L không?")
        List<Product> candidates = List.of();
        if (product == null) {
            List<Product> ranked = matchProducts(question, products.findByShopId(c.getShop().getId()).stream().filter(Product::isActive).toList());
            if (ranked.size() == 1) product = ranked.get(0);
            else candidates = ranked.stream().limit(5).toList();
        }
        ReplySuggestService.AutoAnswer a = replies.autoAnswer(question, product, c.getShop(), c.getBuyer().getFullName(), order, history, candidates);
        if (a.handOff()) {
            say(c, "Câu này cần người bán trả lời trực tiếp. " + HANDOFF_TEXT);
            c.setHumanRequested(true);
            c.setAiPausedUntil(LocalDateTime.now().plusHours(PAUSE_AFTER_HANDOFF_HOURS));
            notifications.notifyCollapsed(c.getShop().getSeller().getId(), NotificationType.MESSAGE,
                    "Trợ lý AI cần bạn trả lời: " + c.getBuyer().getFullName(), NotificationService.cut(question, 120), "/seller/chat?c=" + c.getId());
        } else {
            say(c, a.text());
        }
    }

    /** A message of the assistant in the thread (counts as automatic: not a person's answer). */
    private void say(Conversation c, String text) {
        ChatMessage m = messages.save(ChatMessage.builder()
                .conversation(c)
                .sender(c.getShop().getSeller())
                .senderSide(ChatSide.SHOP)
                .content(NotificationService.cut(text, 2000))
                .autoReply(true)
                .aiReply(true)
                .build());
        c.setLastMessage(NotificationService.cut(text, 300));
        c.setLastMessageAt(m.getCreatedAt());
        c.setBuyerUnread(c.getBuyerUnread() + 1);
        events.publishEvent(new RealtimeEvent(List.of(c.getBuyer().getId(), c.getShop().getSeller().getId()), "chat",
                Map.of("conversationId", c.getId(), "messageId", m.getId())));
    }

    private static final Set<String> COMMON = Set.of("con", "hang", "khong", "shop", "cho", "minh", "toi", "ban", "san", "pham", "nay", "may",
            "bao", "nhieu", "gia", "the", "nao", "co", "ko", "k", "a", "oi", "vay", "nhe", "duoc", "mua", "muon", "hoi", "giao", "ship",
            "size", "mau", "loai", "cai", "chiec", "doi", "tra", "giam", "ma", "voucher", "lau", "ngay", "khi", "nua", "roi", "la", "va", "cua");

    /**
     * The shop's products a question names, best first: whole accent-free words of the question found in the product name.
     * One clear winner -> a single product (the assistant answers about it); several close -> up to the 5 best.
     */
    static List<Product> matchProducts(String question, List<Product> shopProducts) {
        List<String> words = Arrays.stream(TextNormalizer.normalize(question == null ? "" : question).split("[^a-z0-9]+"))
                .filter(w -> w.length() >= 2 && !COMMON.contains(w)).distinct().toList();
        if (words.isEmpty()) return List.of();
        record Hit(Product p, int score) {}
        List<Hit> hits = new ArrayList<>();
        for (Product p : shopProducts) {
            String name = " " + TextNormalizer.normalize(p.getName()).replaceAll("[^a-z0-9]+", " ").trim() + " ";
            int score = 0;
            for (String w : words) if (name.contains(" " + w + " ")) score++;
            if (score > 0) hits.add(new Hit(p, score));
        }
        hits.sort(Comparator.comparingInt(Hit::score).reversed().thenComparing(h -> -Optional.ofNullable(h.p().getSoldCount()).orElse(0)));
        if (hits.isEmpty()) return List.of();
        if (hits.size() == 1 || hits.get(0).score() > hits.get(1).score()) return List.of(hits.get(0).p());
        int best = hits.get(0).score();
        return hits.stream().filter(h -> h.score() >= best - 1).map(Hit::p).limit(5).toList();
    }
}
