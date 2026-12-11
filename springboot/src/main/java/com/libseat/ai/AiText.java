package com.libseat.ai;

import com.libseat.common.Messages;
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
        return prompt(name, Messages.DEFAULT_LOCALE);
    }

    public static String prompt(String name, Locale locale) {
        String directory = Locale.US.equals(locale) ? "ai/prompts/en-US/" : "ai/prompts/";
        try {
            return new ClassPathResource(directory + name + ".txt").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException("Unable to load AI prompt " + name, exception);
        }
    }

    public static String tool(String name) {
        return TOOLS.getMessage(name, null, Messages.currentLocale());
    }
}
