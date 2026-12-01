package com.libseat.common;

import java.util.Locale;
import org.springframework.context.support.ResourceBundleMessageSource;

public final class Messages {
    private static final ResourceBundleMessageSource SOURCE = new ResourceBundleMessageSource();

    static {
        SOURCE.setBasename("i18n/messages");
        SOURCE.setDefaultEncoding("UTF-8");
        SOURCE.setFallbackToSystemLocale(false);
    }

    private Messages() {}

    public static String text(String key, Object... arguments) {
        return SOURCE.getMessage(key, arguments, Locale.SIMPLIFIED_CHINESE);
    }
}
