package com.libseat.ai;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.AssertTrue;

@Getter
@Setter
@ConfigurationProperties("ai")
@Validated
public class AiProperties {
    private Boolean enabled;
    private String apiKey = "";
    @NotBlank private String baseUrl = "https://api.deepseek.com";
    @NotBlank private String model = "deepseek-flash";
    @Min(1) private int maxOutputTokens = 1024;
    private Duration timeout = Duration.ofSeconds(60);
    private Duration sessionTtl = Duration.ofMinutes(30);
    @Min(1) private int maxSessions = 1000;
    @Min(1) private int maxSessionsPerUser = 5;
    @Min(1) private int maxConcurrent = 4;

    public boolean isActive() {
        return enabled != null ? enabled : apiKey != null && !apiKey.isBlank();
    }

    @AssertTrue(message = "AI timeout and session TTL must be positive")
    public boolean isDurationsValid() {
        return timeout != null && timeout.toMillis() > 0 && sessionTtl != null && sessionTtl.toMillis() > 0;
    }
}
