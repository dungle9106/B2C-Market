package com.marketplace.backend.service.ai;

/**
 * The AI configuration in force for one call (admin settings, falling back to the environment variables).
 * provider: openai | claude | gemini | huggingface
 * Gemini is called through Google's OpenAI-compatible endpoint, so it reuses OpenAiProvider (see {@link #forCall()}).
 */
public record AiSettings(boolean enabled, String provider, String openaiKey, String openaiUrl, String openaiModel,
                         String hfUrl, String hfToken, String claudeKey, String claudeUrl, String claudeModel,
                         String geminiKey, String geminiUrl, String geminiModel) {

    public boolean huggingFace() {
        return "huggingface".equalsIgnoreCase(provider);
    }

    public boolean claude() {
        return "claude".equalsIgnoreCase(provider);
    }

    public boolean gemini() {
        return "gemini".equalsIgnoreCase(provider);
    }

    /** "openai" | "claude" | "gemini" | "huggingface" */
    public String providerKey() {
        return huggingFace() ? "huggingface" : claude() ? "claude" : gemini() ? "gemini" : "openai";
    }

    public String model() {
        return huggingFace() ? "vistral-7b-shoppi" : claude() ? claudeModel : gemini() ? geminiModel : openaiModel;
    }

    public boolean configured() {
        if (huggingFace()) return hfUrl != null && !hfUrl.isBlank();
        if (claude()) return claudeKey != null && !claudeKey.isBlank();
        if (gemini()) return geminiKey != null && !geminiKey.isBlank();
        return openaiKey != null && !openaiKey.isBlank();
    }

    /** OpenAI key available (the semantic search's embeddings use OpenAI whatever model answers the chat). */
    public boolean openaiReady() {
        return openaiKey != null && !openaiKey.isBlank();
    }

    /**
     * Gemini accepts several keys and models separated by commas / new lines ("key1, key2" and
     * "gemini-3.5-flash, gemini-2.5-flash-lite"): one setting per key x model, models first, so a model whose
     * free quota is used up gives way to the next one, then to the next key (another Google project).
     * Other providers: just this setting.
     */
    public java.util.List<AiSettings> candidates() {
        if (!gemini()) return java.util.List.of(this);
        java.util.List<String> keys = splitList(geminiKey), models = splitList(geminiModel);
        if (keys.isEmpty() || models.isEmpty()) return java.util.List.of(this);
        java.util.List<AiSettings> out = new java.util.ArrayList<>();
        for (String k : keys) for (String m : models) out.add(new AiSettings(enabled, provider, openaiKey, openaiUrl, openaiModel,
                hfUrl, hfToken, claudeKey, claudeUrl, claudeModel, k, geminiUrl, m));
        return out;
    }

    public static java.util.List<String> splitList(String s) {
        if (s == null) return java.util.List.of();
        return java.util.Arrays.stream(s.split("[,;\\s]+")).map(String::trim).filter(x -> !x.isEmpty()).distinct().toList();
    }

    /** The settings handed to the provider: for Gemini, its key/endpoint/model in the OpenAI slots. */
    public AiSettings forCall() {
        if (!gemini()) return this;
        return new AiSettings(enabled, provider, geminiKey, geminiUrl, geminiModel, hfUrl, hfToken,
                claudeKey, claudeUrl, claudeModel, geminiKey, geminiUrl, geminiModel);
    }
}
