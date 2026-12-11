package com.libseat.ai;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.AssertTrue;
import org.springframework.util.StringUtils;

@Getter
@Setter
@ConfigurationProperties("ai")
@Validated
public class AiProperties {
    private Boolean enabled;
    private String provider = "";
    private Gemini gemini = new Gemini();
    private String apiKey = "";
    private String baseUrl = "";
    private String model = "";
    @Min(1) private int maxOutputTokens = 1024;
    private Duration timeout = Duration.ofSeconds(60);
    private Duration sessionTtl = Duration.ofMinutes(30);
    @Min(1) private int maxSessions = 1000;
    @Min(1) private int maxSessionsPerUser = 5;
    @Min(1) private int maxConcurrent = 4;

    public boolean isActive() {
        String selected = selectedProvider();
        if (Boolean.FALSE.equals(enabled)) return false;
        boolean hasKey = StringUtils.hasText(selected.equals("gemini") ? gemini.getApiKey() : apiKey);
        if (StringUtils.hasText(provider) && !hasKey) throw new IllegalStateException(
                "AI_PROVIDER=" + selected + " requires " + (selected.equals("gemini") ? "GEMINI_API_KEY" : "DEEPSEEK_API_KEY"));
        return enabled != null ? enabled : hasKey;
    }

    public String selectedProvider() {
        String value = provider == null ? "" : provider.strip().toLowerCase(java.util.Locale.ROOT);
        if (!value.isEmpty() && !value.equals("deepseek") && !value.equals("gemini"))
            throw new IllegalStateException("AI_PROVIDER must be deepseek or gemini");
        if (!value.isEmpty()) return value;
        return StringUtils.hasText(apiKey) || !StringUtils.hasText(gemini.getApiKey()) ? "deepseek" : "gemini";
    }

    @Getter @Setter
    public static class Gemini {
        private String apiKey = "";
        private String model = "";
        private String baseUrl = "";
        private String thinkingLevel = "MINIMAL";
    }

    @AssertTrue(message = "AI timeout and session TTL must be positive")
    public boolean isDurationsValid() {
        return timeout != null && timeout.toMillis() > 0 && sessionTtl != null && sessionTtl.toMillis() > 0;
    }
}
