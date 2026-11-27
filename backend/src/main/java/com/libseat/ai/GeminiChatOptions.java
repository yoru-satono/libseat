package com.libseat.ai;

import org.springframework.ai.google.genai.GoogleGenAiChatOptions;

/** 2.0.3 restores temperature/topP defaults even when null; Gemini 3.5 requests must omit them. */
final class GeminiChatOptions extends GoogleGenAiChatOptions {
    GeminiChatOptions(GoogleGenAiChatOptions source) {
        super(source.getModel(),source.getFrequencyPenalty(),source.getMaxOutputTokens(),source.getPresencePenalty(),
                source.getStopSequences(),null,null,null,source.getToolChoice(),source.getToolCallbacks(),source.getToolContext(),
                null,source.getResponseMimeType(),source.getResponseSchema(),source.getThinkingBudget(),source.getIncludeThoughts(),
                source.getThinkingLevel(),source.getIncludeExtendedUsageMetadata(),source.getCachedContentName(),source.getUseCachedContent(),
                source.getAutoCacheThreshold(),source.getAutoCacheTtl(),source.getGoogleSearchRetrieval(),source.getIncludeServerSideToolInvocations(),
                source.getSafetySettings(),source.getLabels(),source.getServiceTier());
    }
    @Override public Double getTemperature(){return null;}
    @Override public Double getTopP(){return null;}
    @Override public Integer getTopK(){return null;}
}
