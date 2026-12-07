package com.marketplace.backend.service;

import com.marketplace.backend.entity.*;
import com.marketplace.backend.repository.ChatMessageRepository;
import com.marketplace.backend.repository.ConversationRepository;
import com.marketplace.backend.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The shop's AI assistant: when it answers, when it hands the thread to the seller. */
class ShopChatAiTest {

    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ChatMessageRepository messages = mock(ChatMessageRepository.class);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final ReplySuggestService replies = mock(ReplySuggestService.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private ShopChatAi ai;
    private Conversation c;
    private final List<ChatMessage> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        ai = new ShopChatAi(conversations, messages, orders, mock(com.marketplace.backend.repository.ProductRepository.class), replies, notifications, mock(ApplicationEventPublisher.class),
                mock(PlatformTransactionManager.class));
        User seller = User.builder().id(2L).fullName("Chủ shop").build();
        User buyer = User.builder().id(3L).fullName("An").build();
        Shop shop = Shop.builder().id(1L).name("ZEZE").seller(seller).active(true).chatAiEnabled(true).chatAiMode("ALWAYS").build();
        c = Conversation.builder().id(10L).buyer(buyer).shop(shop).build();
        when(conversations.findById(10L)).thenReturn(Optional.of(c));
        when(messages.save(any())).thenAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            m.setId(100L + saved.size());
            saved.add(m);
            return m;
        });
        when(orders.findByBuyerIdAndShopIdOrderByCreatedAtDesc(anyLong(), anyLong())).thenReturn(List.of());
        when(messages.findFirstByConversationIdAndProductIsNotNullOrderByIdDesc(anyLong())).thenReturn(Optional.empty());
    }

    private void thread(String... buyerTexts) {
        List<ChatMessage> newestFirst = new ArrayList<>();
        long id = 1;
        for (String t : buyerTexts) newestFirst.add(0, ChatMessage.builder().id(id++).conversation(c).senderSide(ChatSide.BUYER).content(t).build());
        when(messages.findByConversationIdOrderByIdDesc(eq(10L), any())).thenReturn(newestFirst);
    }

    @Test
    void buyersAskingForAPersonAreRecognised() {
        assertTrue(ShopChatAi.wantsHuman("cho mình gặp người bán"));
        assertTrue(ShopChatAi.wantsHuman("Tôi muốn nói chuyện với người thật"));
        assertTrue(ShopChatAi.wantsHuman("liên hệ shop giúp mình"));
        assertFalse(ShopChatAi.wantsHuman("sản phẩm này còn hàng không"));
        assertFalse(ShopChatAi.wantsHuman("nhân viên giao hàng gọi mình chưa"));
    }

    @Test
    void activeOnlyWhenSwitchedOnAndNoPersonInCharge() {
        LocalDateTime now = LocalDateTime.now();
        assertTrue(ShopChatAi.active(c, now));
        c.setAiPausedUntil(now.plusHours(1));
        assertFalse(ShopChatAi.active(c, now));
        c.setAiPausedUntil(now.minusMinutes(1));
        assertTrue(ShopChatAi.active(c, now));
        c.getShop().setChatAiEnabled(false);
        assertFalse(ShopChatAi.active(c, now));
    }

    @Test
    void awayModeAnswersOnlyOutsideWorkingHours() {
        Shop s = c.getShop();
        s.setChatAiMode("AWAY");
        s.setChatHoursStart("08:00");
        s.setChatHoursEnd("22:00");
        assertFalse(ShopChatAi.active(c, LocalDateTime.of(2026, 12, 8, 10, 0)));
        assertTrue(ShopChatAi.active(c, LocalDateTime.of(2026, 12, 8, 23, 30)));
    }

    @Test
    void answersTheQuestionFromTheShopsData() {
        thread("sản phẩm này còn hàng không");
        when(replies.autoAnswer(anyString(), any(), any(), anyString(), any(), anyList(), anyList()))
                .thenReturn(new ReplySuggestService.AutoAnswer("Dạ còn hàng bạn nhé!", false, "ai"));
        ai.answer(10L, 1L);
        assertEquals(1, saved.size());
        assertTrue(saved.get(0).isAiReply());
        assertEquals("Dạ còn hàng bạn nhé!", saved.get(0).getContent());
        assertFalse(c.isHumanRequested());
    }

    @Test
    void handsOverWhatItCannotSettle() {
        thread("hàng bị lỗi, mình muốn hoàn tiền");
        when(replies.autoAnswer(anyString(), any(), any(), anyString(), any(), anyList(), anyList()))
                .thenReturn(new ReplySuggestService.AutoAnswer(null, true, "ai"));
        ai.answer(10L, 1L);
        assertTrue(c.isHumanRequested());
        assertNotNull(c.getAiPausedUntil());
        assertTrue(saved.get(0).getContent().contains("người bán"));
        verify(notifications).notifyCollapsed(eq(2L), any(), contains("Trợ lý AI cần bạn"), anyString(), anyString());
    }

    @Test
    void aBurstOfMessagesIsAnsweredOnce() {
        thread("shop ơi", "áo này còn size M không");
        ai.answer(10L, 1L);   // the first message's job: a newer one exists, its own job answers
        assertTrue(saved.isEmpty());
        verifyNoInteractions(replies);
    }

    @Test
    void askingForAPersonPausesTheAssistantAndTellsTheSeller() {
        ai.requestHuman(c);
        assertTrue(c.isHumanRequested());
        assertFalse(ShopChatAi.active(c, LocalDateTime.now()));
        ai.requestHuman(c);   // twice: one message, one notification
        assertEquals(1, saved.size());
        verify(notifications, times(1)).notifyCollapsed(eq(2L), any(), contains("gặp người bán"), anyString(), anyString());

        ShopChatAi.sellerAnswered(c);
        assertFalse(c.isHumanRequested());
    }

    @Test
    void questionNamingAProductOfTheShopFindsIt() {
        Product ao = Product.builder().id(1L).name("Áo thun cotton nam").soldCount(5).build();
        Product quan = Product.builder().id(2L).name("Quần jean nam ống suông").soldCount(9).build();
        Product non = Product.builder().id(3L).name("Nón lưỡi trai").soldCount(1).build();
        List<Product> shop = List.of(ao, quan, non);

        assertEquals(List.of(ao), ShopChatAi.matchProducts("áo thun còn size L không shop?", shop));
        assertEquals(List.of(non), ShopChatAi.matchProducts("non luoi trai bao nhieu vay", shop));
        // "nam" is in two names, neither wins: both are offered, best seller first
        assertEquals(List.of(quan, ao), ShopChatAi.matchProducts("đồ nam", shop));
        // nothing named: no guess
        assertTrue(ShopChatAi.matchProducts("còn hàng không shop?", shop).isEmpty());
    }
}
