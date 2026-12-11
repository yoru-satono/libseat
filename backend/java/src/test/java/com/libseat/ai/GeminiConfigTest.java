package com.libseat.ai;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.google.genai.common.GoogleGenAiThinkingLevel;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import static org.assertj.core.api.Assertions.*;

class GeminiConfigTest {
    final ApplicationContextRunner context=new ApplicationContextRunner().withUserConfiguration(AiConfig.class,DeepSeekModelConfiguration.class,GeminiModelConfiguration.class);
    @Test void geminiKeyAloneCreatesOneClientWithNoStartupRequest(){
        context.withPropertyValues("ai.gemini.api-key=fixture-key","ai.gemini.base-url=http://127.0.0.1:1").run(app -> {
            assertThat(app).hasNotFailed().hasSingleBean(ChatModel.class).hasSingleBean(AiGateway.class);
            assertThat(app.getBean(ChatModel.class)).isInstanceOf(GeminiChatModel.class);
            var options=(GoogleGenAiChatOptions)app.getBean(ChatModel.class).getOptions();
            assertThat(options.getModel()).isEqualTo("gemini-3.5-flash-lite");assertThat(options.getThinkingLevel()).isEqualTo(GoogleGenAiThinkingLevel.MINIMAL);
            assertThat(options.getTemperature()).isNull();assertThat(options.getTopP()).isNull();assertThat(options.getTopK()).isNull();assertThat(options.getCandidateCount()).isNull();assertThat(options.getIncludeThoughts()).isTrue();
        });
    }
    @Test void bothKeysDefaultToDeepSeekAndExplicitGeminiUsesOnlyItsOwnSettings(){
        var both=context.withPropertyValues("ai.api-key=deepseek-fixture","ai.model=deepseek-custom","ai.base-url=http://127.0.0.1:1","ai.gemini.api-key=gemini-fixture","ai.gemini.model=gemini-custom","ai.gemini.base-url=http://127.0.0.1:2");
        both.run(app -> assertThat(app.getBean(ChatModel.class).getOptions().getModel()).isEqualTo("deepseek-custom"));
        both.withPropertyValues("ai.provider=gemini").run(app -> {
            assertThat(app).hasNotFailed().hasSingleBean(ChatModel.class);assertThat(app.getBean(ChatModel.class).getOptions().getModel()).isEqualTo("gemini-custom");
        });
        both.withPropertyValues("ai.provider=deepseek").run(app -> assertThat(app.getBean(ChatModel.class)).isNotInstanceOf(GeminiChatModel.class));
    }
    @Test void explicitSelectionRequiresMatchingKeyRatherThanUsingTheOtherKey(){
        context.withPropertyValues("ai.provider=gemini","ai.api-key=deepseek-fixture").run(app -> assertThat(app).hasFailed().getFailure().hasMessage("AI_PROVIDER=gemini requires GEMINI_API_KEY"));
        context.withPropertyValues("ai.provider=deepseek","ai.gemini.api-key=gemini-fixture").run(app -> assertThat(app).hasFailed().getFailure().hasMessage("AI_PROVIDER=deepseek requires DEEPSEEK_API_KEY"));
    }
    @Test void disableCreatesNoModelEvenWhenSelectedProviderHasNoKey(){
        context.withPropertyValues("ai.enabled=false","ai.provider=gemini").run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(ChatModel.class).doesNotHaveBean(AiGateway.class));
        context.withPropertyValues("ai.enabled=false","ai.api-key=deepseek-fixture","ai.gemini.api-key=gemini-fixture").run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(ChatModel.class));
    }
    @Test void invalidProviderAlwaysFailsIncludingWhenDisabled(){
        for(String enabled:new String[]{"true","false"})context.withPropertyValues("ai.provider=other","ai.enabled="+enabled).run(app -> assertThat(app).hasFailed().getFailure().hasMessage("AI_PROVIDER must be deepseek or gemini"));
    }
    @Test void blankKeysDoNotEnableAndBlankProviderUsesAutomaticSelection(){
        context.withPropertyValues("ai.provider= ","ai.api-key= ","ai.gemini.api-key= ").run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(ChatModel.class));
        context.withPropertyValues("ai.provider= ","ai.gemini.api-key=fixture","ai.enabled=").run(app -> assertThat(app).hasNotFailed().hasSingleBean(ChatModel.class));
    }
    @ParameterizedTest @ValueSource(strings={"DEFAULT","MINIMAL","LOW","MEDIUM","HIGH"})
    void thinkingLevelIsSelectableWithoutThinkingBudget(String level){
        context.withPropertyValues("ai.gemini.api-key=fixture","ai.gemini.thinking-level="+level,"ai.max-output-tokens=64").run(app -> {
            assertThat(app).hasNotFailed();var options=(GoogleGenAiChatOptions)app.getBean(ChatModel.class).getOptions();
            assertThat(options.getThinkingBudget()).isNull();assertThat(options.getMaxOutputTokens()).isEqualTo(64);
            assertThat(options.getThinkingLevel()).isEqualTo(level.equals("DEFAULT")?null:GoogleGenAiThinkingLevel.valueOf(level));
        });
    }
    @Test void unknownThinkingLevelFailsWithoutEchoingCredentials(){
        context.withPropertyValues("ai.gemini.api-key=fixture-secret","ai.gemini.thinking-level=bogus").run(app -> {
            assertThat(app).hasFailed().getFailure().hasRootCauseMessage("GEMINI_THINKING_LEVEL must be DEFAULT, MINIMAL, LOW, MEDIUM or HIGH");
            var trace=new java.io.StringWriter();app.getStartupFailure().printStackTrace(new java.io.PrintWriter(trace));assertThat(trace.toString()).doesNotContain("fixture-secret");
        });
    }
    @Test void actualYamlSupportsSingleGeminiEnvironmentKey(){
        context.withPropertyValues("spring.config.location=classpath:/application.yml","spring.profiles.active=prod")
                .withInitializer(app -> app.getEnvironment().getPropertySources().addFirst(new SystemEnvironmentPropertySource("gemini-test-env",Map.of("GEMINI_API_KEY","fixture","DEEPSEEK_API_KEY","","AI_PROVIDER",""))))
                .withInitializer(new ConfigDataApplicationContextInitializer()).run(app -> {
                    assertThat(app).hasNotFailed().hasSingleBean(ChatModel.class);assertThat(app.getBean(ChatModel.class).getOptions().getModel()).isEqualTo("gemini-3.5-flash-lite");
                });
    }
}
