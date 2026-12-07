package com.marketplace.backend.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Cache of the chatbot's language-model answers (ChatbotService, RAG path): the same question with the same context
 * is answered from memory, no paid call, in milliseconds.
 *
 * The key is a hash of the whole prompt (system prompt with the products found, the policies and the conversation so
 * far) plus the question. So an answer is only reused when everything the model would have seen is identical: two
 * buyers asking "phí ship thế nào" as their first message share it; a follow-up, a buyer's own orders or a price that
 * changed give a different prompt, hence no hit. Answers that mention the buyer's orders are never stored (see
 * ChatbotService). Kept 10 minutes (stock and prices move), at most 2000 answers.
 */
@Component
public class ChatAnswerCache {

    private final Cache<String, String> answers;
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();

    public ChatAnswerCache() {
        this(Duration.ofMinutes(10), 2000);
    }

    ChatAnswerCache(Duration ttl, long maxSize) {
        this.answers = Caffeine.newBuilder().expireAfterWrite(ttl).maximumSize(maxSize).build();
    }

    /** The cached answer, or compute() (the model call) stored when it gave a usable answer. */
    public String get(String systemPrompt, String question, Supplier<String> compute) {
        String key = key(systemPrompt, question);
        String cached = answers.getIfPresent(key);
        if (cached != null) {
            hits.incrementAndGet();
            return cached;
        }
        misses.incrementAndGet();
        String answer = compute.get();
        if (answer != null && !answer.isBlank()) answers.put(key, answer);
        return answer;
    }

    static String key(String systemPrompt, String question) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(systemPrompt.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(question.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> stats() {
        long h = hits.get(), m = misses.get();
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("hits", h);
        s.put("misses", m);
        s.put("hitRate", h + m == 0 ? 0.0 : Math.round(1000.0 * h / (h + m)) / 1000.0);
        s.put("size", answers.estimatedSize());
        s.put("ttlMinutes", 10);
        return s;
    }

    public void clear() {
        answers.invalidateAll();
    }
}
