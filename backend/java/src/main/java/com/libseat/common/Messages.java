package com.libseat.common;

import java.util.Locale;
import java.util.function.Supplier;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

public final class Messages {
    public static final Locale DEFAULT_LOCALE = Locale.SIMPLIFIED_CHINESE;
    private static final ResourceBundleMessageSource SOURCE = new ResourceBundleMessageSource();

    static {
        SOURCE.setBasename("i18n/messages");
        SOURCE.setDefaultEncoding("UTF-8");
        SOURCE.setFallbackToSystemLocale(false);
    }

    public record Localized(String key, Object[] arguments) {
        public String render() { return text(key, arguments); }
    }
    public static Localized message(String key, Object... arguments) { return new Localized(key, arguments); }
    private Messages() {}

    public static Locale language(String tag) {
        if (tag == null) return DEFAULT_LOCALE;
        return Locale.forLanguageTag(tag).getLanguage().equals("en") ? Locale.US : DEFAULT_LOCALE;
    }

    public static Locale acceptLanguage(String header) {
        if (header == null || header.isBlank()) return DEFAULT_LOCALE;
        try {
            for (var range : Locale.LanguageRange.parse(header)) {
                if (range.getWeight() == 0) continue;
                switch (Locale.forLanguageTag(range.getRange()).getLanguage()) {
                    case "en": return Locale.US;
                    case "zh": return DEFAULT_LOCALE;
                    default: break;
                }
            }
        } catch (IllegalArgumentException invalid) {
            // Invalid headers use the application default.
        }
        return DEFAULT_LOCALE;
    }

    public static Locale currentLocale() {
        LocaleContext context = LocaleContextHolder.getLocaleContext();
        return context == null || context.getLocale() == null
                ? DEFAULT_LOCALE : language(context.getLocale().toLanguageTag());
    }

    public static String text(String key, Object... arguments) {
        return text(currentLocale(), key, arguments);
    }

    public static String text(Locale locale, String key, Object... arguments) {
        return SOURCE.getMessage(key, arguments, locale);
    }

    public static <T> T withLocale(Locale locale, Supplier<T> action) {
        var previous = LocaleContextHolder.getLocaleContext();
        LocaleContextHolder.setLocale(locale);
        try {
            return action.get();
        } finally {
            LocaleContextHolder.setLocaleContext(previous);
        }
    }

    public static void withLocale(Locale locale, Runnable action) {
        withLocale(locale, () -> {
            action.run();
            return null;
        });
    }
}
