package com.libseat.common;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum ErrorCode {

    // ── 成功 ──────────────────────────────────────────────────────────────
    SUCCESS("00000", "success"),

    // ── A0 用户端错误 ──────────────────────────────────────────────────────
    NOT_LOGGED_IN("A0100", Messages.text("error.A0100")),
    TOKEN_EXPIRED("A0201", Messages.text("error.A0201")),
    TOKEN_INVALID("A0202", Messages.text("error.A0202")),
    FORBIDDEN("A0301", Messages.text("error.A0301")),
    PARAM_INVALID("A0400", Messages.text("error.A0400")),
    PARAM_MISSING("A0401", Messages.text("error.A0401")),
    PARAM_FORMAT_ERROR("A0402", Messages.text("error.A0402")),
    RESOURCE_NOT_FOUND("A0410", Messages.text("error.A0410")),
    EXPORT_LIMIT_EXCEEDED("A0420", Messages.text("error.A0420")),
    USER_NO_DUPLICATE("A0500", Messages.text("error.A0500")),
    EMAIL_DUPLICATE("A0501", Messages.text("error.A0501")),
    LIBRARY_NAME_DUPLICATE("A0502", Messages.text("error.A0502")),
    WRONG_CREDENTIALS("A0600", Messages.text("error.A0600")),
    ACCOUNT_LOCKED("A0601", Messages.text("error.A0601")),
    ACCOUNT_SUSPENDED("A0602", Messages.text("error.A0602")),
    ACCOUNT_INACTIVE("A0603", Messages.text("error.A0603")),

    // ── B0 业务规则错误 ────────────────────────────────────────────────────
    SEAT_UNAVAILABLE("B0100", Messages.text("error.B0100")),
    RESERVATION_CONFLICT("B0200", Messages.text("error.B0200")),
    RESERVATION_TOO_EARLY("B0201", Messages.text("error.B0201")),
    RESERVATION_DURATION_INVALID("B0202", Messages.text("error.B0202")),
    RESERVATION_OUT_OF_HOURS("B0203", Messages.text("error.B0203")),
    DAILY_LIMIT_EXCEEDED("B0210", Messages.text("error.B0210")),
    RESERVATION_ALREADY_STARTED("B0300", Messages.text("error.B0300")),
    RESERVATION_CANCEL_TOO_LATE("B0301", Messages.text("error.B0301")),
    CHECKIN_WINDOW_CLOSED("B0400", Messages.text("error.B0400")),
    RENEW_SEAT_OCCUPIED("B0500", Messages.text("error.B0500")),
    RENEW_WINDOW_CLOSED("B0501", Messages.text("error.B0501")),
    WAITLIST_DUPLICATE("B0600", Messages.text("error.B0600")),
    WAITLIST_NOT_CANCELLABLE("B0601", Messages.text("error.B0601")),

    SEAT_NO_DUPLICATE("A0503", Messages.text("error.A0503")),
    CHECKOUT_INVALID("B0700", Messages.text("error.B0700")),

    // ── C0 服务端错误 ──────────────────────────────────────────────────────
    INTERNAL_ERROR("C0001", Messages.text("error.C0001")),
    SERVICE_UNAVAILABLE("C0002", Messages.text("error.C0002"));

    private final String code;
    private final String message;
}
