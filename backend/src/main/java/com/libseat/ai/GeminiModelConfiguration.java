package com.libseat.ai;

import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.google.genai.*;
import org.springframework.ai.google.genai.common.GoogleGenAiThinkingLevel;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.*;
import org.springframework.core.retry.*;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/** API-key Developer API only; no ADC, Vertex AI or provider auto-configuration. */
@Configuration(proxyBeanMethods=false)
@Conditional(GeminiModelConfiguration.Selected.class)
public class GeminiModelConfiguration {
    @Bean
    ChatModel aiChatModel(AiProperties properties) {
        var gemini=properties.getGemini();
        if(!StringUtils.hasText(gemini.getApiKey())) throw new IllegalStateException("AI_ENABLED=true requires GEMINI_API_KEY");
        String model=StringUtils.hasText(gemini.getModel())?gemini.getModel():"gemini-3.5-flash-lite";
        String level=StringUtils.hasText(gemini.getThinkingLevel())?gemini.getThinkingLevel().strip().toUpperCase(java.util.Locale.ROOT):"MINIMAL";
        if(!java.util.Set.of("DEFAULT","MINIMAL","LOW","MEDIUM","HIGH").contains(level))
            throw new IllegalStateException("GEMINI_THINKING_LEVEL must be DEFAULT, MINIMAL, LOW, MEDIUM or HIGH");
        var options=GoogleGenAiChatOptions.builder().model(model).temperature(null).topP(null).topK(null)
                .candidateCount(null).maxOutputTokens(properties.getMaxOutputTokens()).includeThoughts(true)
                .includeExtendedUsageMetadata(true).googleSearchRetrieval(false);
        if(!level.equals("DEFAULT"))options.thinkingLevel(GoogleGenAiThinkingLevel.valueOf(level));
        var http=HttpOptions.builder().timeout(Math.toIntExact(properties.getTimeout().toMillis()))
                .retryOptions(HttpRetryOptions.builder().attempts(1).build());
        if(StringUtils.hasText(gemini.getBaseUrl()))http.baseUrl(gemini.getBaseUrl());
        var client=Client.builder().apiKey(gemini.getApiKey()).vertexAI(false).httpOptions(http.build()).build();
        try {
            var raw=GoogleGenAiChatModel.builder().genAiClient(client).options(options.build())
                    .retryTemplate(new RetryTemplate(RetryPolicy.withMaxRetries(0))).build();
            org.slf4j.LoggerFactory.getLogger(GeminiModelConfiguration.class).info("AI provider=gemini model={}",model);
            return new GeminiChatModel(raw);
        } catch(RuntimeException failure){client.close();throw failure;}
    }
    static final class Selected implements Condition {
        @Override public boolean matches(ConditionContext context,AnnotatedTypeMetadata metadata){
            var properties=Binder.get(context.getEnvironment()).bind("ai",AiProperties.class).orElseGet(AiProperties::new);
            return properties.isActive() && properties.selectedProvider().equals("gemini");
        }
    }
}
