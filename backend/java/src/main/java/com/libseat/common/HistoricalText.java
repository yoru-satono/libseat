package com.libseat.common;

public final class HistoricalText {
    private HistoricalText() {}
    public static String cancelReason(String type, String fallback) {
        if ("ADMIN".equals(type)) return Messages.text("reservationService.setCancelReason2");
        if ("CHECKOUT_UNUSED_RENEWAL".equals(type)) return Messages.text("reservationService.setCancelReason");
        return fallback;
    }
}
