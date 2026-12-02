package com.libseat.common;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

class MessageResourcesTest {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\w+}|%[sd]");

    @Test
    void englishResourcesCoverEveryMessageAndKeepItsParameters() throws Exception {
        for (String basename : new String[]{"i18n/messages", "ValidationMessages", "ai/prompts/tools"}) {
            var chinese = load(basename + ".properties");
            var english = load(basename + "_en_US.properties");
            assertThat(english.stringPropertyNames()).isEqualTo(chinese.stringPropertyNames());
            for (String key : chinese.stringPropertyNames()) {
                assertThat(english.getProperty(key)).as(key).isNotBlank();
                assertThat(PLACEHOLDER.matcher(english.getProperty(key)).results().map(m -> m.group()).sorted().toList())
                        .as(key)
                        .isEqualTo(PLACEHOLDER.matcher(chinese.getProperty(key)).results().map(m -> m.group()).sorted().toList());
            }
        }
    }

    @Test
    void nestedLocaleScopesRestoreTheCallerLocale() {
        assertThat(Messages.currentLocale()).isEqualTo(Messages.DEFAULT_LOCALE);
        Messages.withLocale(Locale.US, () -> {
            assertThat(ErrorCode.NOT_LOGGED_IN.getMessage()).isEqualTo("Sign in required");
            assertThat(Messages.withLocale(Messages.DEFAULT_LOCALE, ErrorCode.NOT_LOGGED_IN::getMessage)).isEqualTo("未登录");
            assertThat(Messages.currentLocale()).isEqualTo(Locale.US);
        });
        assertThat(ErrorCode.NOT_LOGGED_IN.getMessage()).isEqualTo("未登录");
    }

    private static Properties load(String path) throws Exception {
        var properties = new Properties();
        try (var reader = new InputStreamReader(new ClassPathResource(path).getInputStream(), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
