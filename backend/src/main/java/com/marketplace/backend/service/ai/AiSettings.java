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

    /** The settings handed to the provider: for Gemini, its key/endpoint/model in the OpenAI slots. */
    public AiSettings forCall() {
        if (!gemini()) return this;
        return new AiSettings(enabled, provider, geminiKey, geminiUrl, geminiModel, hfUrl, hfToken,
                claudeKey, claudeUrl, claudeModel, geminiKey, geminiUrl, geminiModel);
    }
}
