package com.libseat.ai;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.assertThat;

class AiConfigTest {
    final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(AiConfig.class);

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
}
