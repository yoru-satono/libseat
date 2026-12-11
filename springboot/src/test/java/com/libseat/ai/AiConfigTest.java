package com.libseat.ai;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;
import java.util.Map;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class AiConfigTest {
    final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(AiConfig.class, DeepSeekModelConfiguration.class, GeminiModelConfiguration.class);

    @Test void disabledNeedsNoKeyOrProvider() {
        context.run(app -> { assertThat(app).hasNotFailed(); assertThat(app).doesNotHaveBean(AiGateway.class); });
    }
    @Test void enabledWithoutKeyFailsClearly() {
        context.withPropertyValues("ai.enabled=true").run(app ->
                assertThat(app).hasFailed().getFailure().hasRootCauseMessage("AI_ENABLED=true requires DEEPSEEK_API_KEY"));
    }
    @Test void enabledCreatesClientWithoutContactingProviderAtStartup() {
        context.withPropertyValues("ai.enabled=true", "ai.api-key=fixture-key", "ai.base-url=http://127.0.0.1:1")
                .run(app -> assertThat(app).hasNotFailed().hasSingleBean(AiGateway.class));
    }
    @Test void invalidLimitsFailConfigurationBinding() {
        context.withPropertyValues("ai.max-concurrent=0").run(app -> assertThat(app).hasFailed());
    }

    @Test void keyAloneCreatesClient() {
        context.withPropertyValues("ai.api-key=fixture-key").run(app -> {
            assertThat(app).hasNotFailed().hasSingleBean(AiGateway.class);
            assertThat(app.getBean(AiProperties.class).isActive()).isTrue();
        });
    }

    @Test void blankOptionalFlagStillDetectsKey() {
        context.withPropertyValues("ai.enabled=", "ai.api-key=fixture-key").run(app ->
                assertThat(app).hasNotFailed().hasSingleBean(AiGateway.class));
    }

    @Test void whitespaceKeyDoesNotEnableAi() {
        context.withPropertyValues("ai.api-key=   ").run(app -> {
            assertThat(app).hasNotFailed().doesNotHaveBean(AiGateway.class);
            assertThat(app.getBean(AiProperties.class).isActive()).isFalse();
        });
    }

    @Test void explicitDisableWinsOverKey() {
        context.withPropertyValues("ai.enabled=false", "ai.api-key=fixture-key").run(app -> {
            assertThat(app).hasNotFailed().doesNotHaveBean(AiGateway.class);
            assertThat(app.getBean(AiProperties.class).isActive()).isFalse();
        });
    }

    @Test void singleEnvironmentVariableWorksWithActualApplicationYaml() {
        context.withPropertyValues("spring.config.location=classpath:/application.yml", "spring.profiles.active=prod")
                .withInitializer(app -> app.getEnvironment().getPropertySources().addFirst(
                        new SystemEnvironmentPropertySource("ai-fixture-env", Map.of("DEEPSEEK_API_KEY", "fixture-key"))))
                .withInitializer(new ConfigDataApplicationContextInitializer()).run(app -> {
                    assertThat(app).hasNotFailed().hasSingleBean(AiGateway.class);
                    assertThat(app.getBean(AiProperties.class).isActive()).isTrue();
                    assertThat(app.getBean(ChatModel.class).getOptions().getModel()).isEqualTo("deepseek-flash");
                });
    }

    @Test void explicitModelAndOutputLimitOverrideProviderDefaults() {
        context.withPropertyValues("ai.api-key=fixture-key", "ai.model=custom-model", "ai.max-output-tokens=64")
                .run(app -> {
                    assertThat(app).hasNotFailed();
                    var options = app.getBean(ChatModel.class).getOptions();
                    assertThat(options.getModel()).isEqualTo("custom-model");
                    assertThat(options.getMaxTokens()).isEqualTo(64);
                });
    }

    @Test void emptyConnectionSettingsUseProviderDefaults() {
        context.withPropertyValues("ai.api-key=fixture-key", "ai.model=", "ai.base-url=").run(app -> {
            assertThat(app).hasNotFailed().hasSingleBean(ChatModel.class).hasSingleBean(AiGateway.class);
            assertThat(app.getBean(ChatModel.class).getOptions().getModel()).isEqualTo("deepseek-flash");
        });
    }
}
