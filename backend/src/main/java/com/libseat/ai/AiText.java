package com.libseat.ai;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.core.io.ClassPathResource;

public final class AiText {
    private static final ResourceBundleMessageSource TOOLS = new ResourceBundleMessageSource();

    static {
        TOOLS.setBasename("ai/prompts/tools");
        TOOLS.setDefaultEncoding("UTF-8");
        TOOLS.setFallbackToSystemLocale(false);
    }

    private AiText() {}

    public static String prompt(String name) {
        try {
            return new ClassPathResource("ai/prompts/" + name + ".txt").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException("Unable to load AI prompt " + name, exception);
        }
    }

    public static String tool(String name) {
        return TOOLS.getMessage(name, null, Locale.SIMPLIFIED_CHINESE);
    }
}
