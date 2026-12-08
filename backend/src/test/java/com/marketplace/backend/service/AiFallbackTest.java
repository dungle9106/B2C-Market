package com.marketplace.backend.service;

import com.marketplace.backend.service.ai.AIProvider;
import com.marketplace.backend.service.ai.AiSettings;
import com.marketplace.backend.service.ai.ClaudeProvider;
import com.marketplace.backend.service.ai.HuggingFaceProvider;
import com.marketplace.backend.service.ai.OpenAiProvider;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;

// several Gemini keys / models: one out of quota (429) gives way to the next
class AiFallbackTest {

    private static AiSettings gemini(String keys, String models) {
        return new AiSettings(true, "gemini", null, null, null, null, null, null, null, null,
                keys, "https://example/chat/completions", models);
    }

    @Test
    void keysAndModelsAreSplitModelsFirst() {
        List<AiSettings> c = gemini("k1aaaaaaaa, k2bbbbbbbb", "m-a,m-b").candidates();
        assertThat(c).extracting(AiSettings::geminiKey).containsExactly("k1aaaaaaaa", "k1aaaaaaaa", "k2bbbbbbbb", "k2bbbbbbbb");
        assertThat(c).extracting(AiSettings::model).containsExactly("m-a", "m-b", "m-a", "m-b");
        assertThat(c.get(0).forCall().openaiKey()).isEqualTo("k1aaaaaaaa");
        assertThat(gemini("onlyonekey", "m-a").candidates()).hasSize(1);
    }

    @Test
    void quotaErrorMovesToNextModelAndKeyThenRests() {
        AiOpsService ops = mock(AiOpsService.class);
        AIService ai = new AIService(mock(OpenAiProvider.class), mock(HuggingFaceProvider.class), mock(ClaudeProvider.class), ops);
        List<String> tried = new ArrayList<>();
        AiSettings s = gemini("k1aaaaaaaa,k2bbbbbbbb", "m-a,m-b");

        AIProvider.Completion c = ai.withFallback(s, "TEST", x -> {
            tried.add(x.geminiKey() + "/" + x.model());
            return x.geminiKey().equals("k2bbbbbbbb") && x.model().equals("m-a")
                    ? new AIProvider.Completion("OK", 1, 1, false, null)
                    : AIProvider.Completion.failed("HTTP 429 You exceeded your current quota", 1);
        });
        assertThat(c.text()).isEqualTo("OK");
        assertThat(tried).containsExactly("k1aaaaaaaa/m-a", "k1aaaaaaaa/m-b", "k2bbbbbbbb/m-a");
        verify(ops, times(3)).record(anyString(), any(), any(), anyInt(), isNull());

        // the exhausted ones are skipped on the next call
        tried.clear();
        ai.withFallback(s, "TEST", x -> {
            tried.add(x.geminiKey() + "/" + x.model());
            return new AIProvider.Completion("OK", 1, 1, false, null);
        });
        assertThat(tried).containsExactly("k2bbbbbbbb/m-a");
    }

    @Test
    void otherErrorsAreNotRetried() {
        AIService ai = new AIService(mock(OpenAiProvider.class), mock(HuggingFaceProvider.class), mock(ClaudeProvider.class), mock(AiOpsService.class));
        List<String> tried = new ArrayList<>();
        ai.withFallback(gemini("k1aaaaaaaa,k2bbbbbbbb", "m-a"), "TEST", x -> {
            tried.add(x.geminiKey());
            return AIProvider.Completion.failed("HTTP 400 bad request", 1);
        });
        assertThat(tried).hasSize(1);
    }
}
