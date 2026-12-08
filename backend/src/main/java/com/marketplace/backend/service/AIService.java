package com.marketplace.backend.service;

import com.marketplace.backend.service.ai.AIProvider;
import com.marketplace.backend.service.ai.AiSettings;
import com.marketplace.backend.service.ai.HuggingFaceProvider;
import com.marketplace.backend.service.ai.OpenAiProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

// Facade used by ChatbotService (buyer RAG chatbot), the seller AI tools and the reply suggestions.
// The actual LLM call is delegated to the provider chosen on the admin page "AI & chi phi LLM"
// (falling back to app.ai.provider / the environment variables):
//
//   openai        -> calls OpenAI's API (default, most reliable)
//   huggingface   -> calls the self-hosted fine-tuned Vistral-7B model (see ai-finetune/)
//
// Every call is logged with its tokens and estimated cost (AiOpsService). When AI is switched off,
// not configured or over its monthly budget, callers get no answer and use their rule-based result.
@Service
@RequiredArgsConstructor
public class AIService {

    private final OpenAiProvider openAiProvider;
    private final HuggingFaceProvider huggingFaceProvider;
    private final com.marketplace.backend.service.ai.ClaudeProvider claudeProvider;
    private final AiOpsService ops;

    public String complete(String systemPrompt, String userPrompt) {
        AiSettings s = ops.settings();
        String feature = AiOpsService.featureOfCaller();
        String blocked = ops.blockReason(s);
        if (blocked != null) {
            if (s.configured()) ops.record(feature, s, null, 0, blocked);
            return "[AI tạm dừng] " + blocked;
        }
        AIProvider.Completion c = withFallback(s, feature, x -> provider(x).call(x.forCall(), systemPrompt, userPrompt));
        if (c.error() != null) return "Xin lỗi, trợ lý AI hiện không phản hồi được. Vui lòng thử lại sau.";
        return c.text();
    }

    // key|model -> when its quota may be back: a model/key that answered 429 is skipped for a while
    private final Map<String, Long> exhaustedUntil = new java.util.concurrent.ConcurrentHashMap<>();
    static final long COOLDOWN_MS = 15 * 60_000L;

    /**
     * Runs the call on each configured key x model (several Gemini keys/models), moving on when one is out of
     * quota or overloaded (429 / 503). Every attempt is logged. Returns the first success, or the last failure.
     */
    AIProvider.Completion withFallback(AiSettings s, String feature, java.util.function.Function<AiSettings, AIProvider.Completion> call) {
        java.util.List<AiSettings> all = s.candidates();
        long now = System.currentTimeMillis();
        java.util.List<AiSettings> ready = all.stream().filter(x -> exhaustedUntil.getOrDefault(slot(x), 0L) <= now).toList();
        if (ready.isEmpty()) ready = all;   // all resting: try anyway, the quota may be back
        AIProvider.Completion c = null;
        for (AiSettings x : ready) {
            long start = System.nanoTime();
            c = call.apply(x);
            ops.record(feature, x, c, (int) ((System.nanoTime() - start) / 1_000_000), null);
            if (c.error() == null) {
                exhaustedUntil.remove(slot(x));
                return c;
            }
            if (!retryable(c.error())) return c;
            exhaustedUntil.put(slot(x), System.currentTimeMillis() + COOLDOWN_MS);
        }
        return c;
    }

    static boolean retryable(String error) {
        return error != null && (error.startsWith("HTTP 429") || error.startsWith("HTTP 503") || error.startsWith("HTTP 404"));
    }

    private static String slot(AiSettings x) {
        AiSettings f = x.forCall();
        return x.providerKey() + "|" + Integer.toHexString(String.valueOf(f.openaiKey()).hashCode()) + "|" + x.model();
    }

    private AIProvider provider(AiSettings s) {
        return s.huggingFace() ? huggingFaceProvider : s.claude() ? claudeProvider : openAiProvider;
    }

    public boolean isConfigured() {
        return ops.blockReason(ops.settings()) == null;
    }

    /**
     * The model's answer, or null when AI is off, not configured, over budget or the call failed
     * - callers then use their rule-based result.
     */
    public String completeOrNull(String systemPrompt, String userPrompt) {
        AiSettings s = ops.settings();
        String blocked = ops.blockReason(s);
        if (blocked != null) {
            // switched off / over budget: count the attempt so the admin sees what was refused
            if (s.configured()) ops.record(AiOpsService.featureOfCaller(), s, null, 0, blocked);
            return null;
        }
        String answer = complete(systemPrompt, userPrompt);
        if (answer == null || answer.isBlank() || answer.startsWith("[AI") || answer.startsWith("Xin lỗi, trợ lý AI")) return null;
        return answer.trim();
    }

    /** The model's answer about an image, or null (AI off / over budget / no vision / failed): callers fall back. */
    public String describeImageOrNull(String systemPrompt, String userPrompt, byte[] image, String mime) {
        AiSettings s = ops.settings();
        String feature = AiOpsService.featureOfCaller();
        String blocked = ops.blockReason(s);
        if (blocked != null) {
            if (s.configured()) ops.record(feature, s, null, 0, blocked);
            return null;
        }
        AIProvider.Completion c = withFallback(s, feature, x -> provider(x).callWithImage(x.forCall(), systemPrompt, userPrompt, image, mime));
        return c.error() != null || c.text() == null || c.text().isBlank() ? null : c.text().trim();
    }

    /** Function calling is available: AI on, configured, within budget, and a provider that supports tools. */
    public boolean supportsTools() {
        AiSettings s = ops.settings();
        return ops.blockReason(s) == null && !s.huggingFace();
    }

    /** One step of a conversation with tools (ShoppingAgent). Never null; a failure comes back with error set. */
    public com.marketplace.backend.service.ai.Agent.Reply converse(String systemPrompt,
                                                                  java.util.List<com.marketplace.backend.service.ai.Agent.Msg> messages,
                                                                  java.util.List<com.marketplace.backend.service.ai.Agent.Tool> tools) {
        AiSettings s = ops.settings();
        String feature = AiOpsService.featureOfCaller();
        String blocked = ops.blockReason(s);
        if (blocked != null) {
            if (s.configured()) ops.record(feature, s, null, 0, blocked);
            return com.marketplace.backend.service.ai.Agent.Reply.failed(blocked);
        }
        com.marketplace.backend.service.ai.Agent.Reply[] last = new com.marketplace.backend.service.ai.Agent.Reply[1];
        withFallback(s, feature, x -> {
            last[0] = provider(x).converse(x.forCall(), systemPrompt, messages, tools);
            return new AIProvider.Completion(last[0].text(), last[0].promptTokens(), last[0].completionTokens(), false, last[0].error());
        });
        return last[0];
    }

    /** Admin "Kiem tra ket noi": one tiny call with the current settings, even when AI is switched off. */
    public Map<String, Object> testConnection() {
        AiSettings s = ops.settings();
        if (!s.configured()) return AdminUserService.map("ok", false, "message", "Chưa cấu hình " + (s.huggingFace() ? "endpoint Hugging Face" : s.claude() ? "API key Claude" : s.gemini() ? "API key Gemini" : "API key OpenAI"));
        // every key x model on its own, so the admin sees which one still has quota
        java.util.List<AiSettings> all = s.candidates();
        java.util.List<String> keys = s.gemini() ? AiSettings.splitList(s.geminiKey()) : java.util.List.of();
        java.util.List<String> lines = new java.util.ArrayList<>();
        boolean anyOk = false;
        int totalMs = 0, tokens = 0;
        String okModel = null;
        for (AiSettings x : all) {
            long start = System.nanoTime();
            AIProvider.Completion c = provider(x).call(x.forCall(), "Bạn là trợ lý kiểm tra kết nối. Chỉ trả lời đúng một từ.", "Trả lời: OK");
            int ms = (int) ((System.nanoTime() - start) / 1_000_000);
            ops.record("CONNECTION_TEST", x, c, ms, null);
            totalMs += ms;
            tokens += c.promptTokens() + c.completionTokens();
            if (c.error() == null) {
                exhaustedUntil.remove(slot(x));
                anyOk = true;
                if (okModel == null) okModel = x.model();
            } else if (retryable(c.error())) {
                exhaustedUntil.put(slot(x), System.currentTimeMillis() + COOLDOWN_MS);
            }
            String who = (keys.size() > 1 ? "Key #" + (keys.indexOf(x.geminiKey()) + 1) + " · " : "") + x.model();
            lines.add(all.size() == 1
                    ? (c.error() == null ? "Kết nối thành công: \"" + OpenAiProviderText.cut(c.text()) + "\"" : c.error())
                    : who + ": " + (c.error() == null ? "OK" : OpenAiProviderText.cut(c.error())));
        }
        return AdminUserService.map("ok", anyOk, "model", okModel != null ? okModel : s.model(), "latencyMs", totalMs,
                "message", String.join(" | ", lines), "tokens", tokens);
    }

    private static final class OpenAiProviderText {
        static String cut(String s) {
            if (s == null) return "";
            return s.length() > 60 ? s.substring(0, 60) + "…" : s.trim();
        }
    }
}
