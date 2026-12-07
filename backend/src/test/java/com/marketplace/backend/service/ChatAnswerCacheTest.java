package com.marketplace.backend.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** The chatbot's language-model answers are reused only when the whole prompt and the question are the same. */
class ChatAnswerCacheTest {

    private final ChatAnswerCache cache = new ChatAnswerCache();
    private final AtomicInteger calls = new AtomicInteger();

    private String ask(String system, String question) {
        return cache.get(system, question, () -> "answer " + calls.incrementAndGet());
    }

    @Test
    void sameQuestionSameContextIsAnsweredOnce() {
        assertEquals("answer 1", ask("ship policy, products A B", "Phí ship thế nào"));
        assertEquals("answer 1", ask("ship policy, products A B", "  phí ship   thế nào "), "spaces and case do not matter");
        assertEquals(1, calls.get(), "one paid call");
        assertEquals(1L, cache.stats().get("hits"));
        assertEquals(0.5, cache.stats().get("hitRate"));
    }

    @Test
    void anyChangeOfContextIsANewCall() {
        ask("products A B", "áo thun");
        ask("products A C", "áo thun");                 // another product found (stock, price changed)
        ask("products A B | history: tìm giày", "áo thun");   // a follow-up in another conversation
        assertEquals(3, calls.get());
    }

    @Test
    void failedCallsAreNotKept() {
        assertNull(cache.get("p", "q", () -> null));
        assertEquals("ok", cache.get("p", "q", () -> "ok"), "the next ask calls the model again");
        assertEquals(0L, cache.stats().get("hits"));
    }

    @Test
    void answersExpire() throws InterruptedException {
        ChatAnswerCache shortLived = new ChatAnswerCache(Duration.ofMillis(50), 10);
        shortLived.get("p", "q", () -> "first");
        Thread.sleep(120);
        assertEquals("second", shortLived.get("p", "q", () -> "second"));
    }
}
