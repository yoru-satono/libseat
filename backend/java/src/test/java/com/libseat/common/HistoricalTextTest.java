package com.libseat.common;

import com.libseat.entity.*;
import com.libseat.persistence.model.*;
import com.libseat.exception.BusinessException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class HistoricalTextTest {
    @Test void notificationRendersWithoutChangingTheOriginalSnapshot() {
        var n = new NotificationRow(); var u = new UserRow(); u.setPreferredLocale("zh-CN"); n.setUserId(u.getId());
        n.setType(NotificationType.RESERVATION_SUCCESS);
        NotificationText.prepare(n, u, "原始馆名", "2026-12-02", "09:00", "10:00", "A01");
        String original = n.getContent();
        Messages.withLocale(Locale.US, () -> {
            assertThat(NotificationText.render(n.getTemplateId(),n.getTemplateArgs(),n.getTitle(),n.getContent())[1]).contains("原始馆名", "A01").isNotEqualTo(original);
        });
        assertThat(n.getContent()).isEqualTo(original);
        n.setTemplateArgs(Map.of());
        assertThat(NotificationText.render(n.getTemplateId(),n.getTemplateArgs(),n.getTitle(),n.getContent())[1]).isEqualTo(original);
        n.setTemplateId("future:v2");
        assertThat(NotificationText.render(n.getTemplateId(),n.getTemplateArgs(),n.getTitle(),n.getContent())[1]).isEqualTo(original);
    }
    @Test void numericLockArgumentsSurviveJsonCompatibleStorage() {
        var n = new NotificationRow(); var u = new UserRow(); n.setUserId(u.getId()); n.setType(NotificationType.ACCOUNT_LOCKED);
        NotificationText.prepare(n, u, 5, 30);
        Messages.withLocale(Locale.US, () -> assertThat(NotificationText.render(n.getTemplateId(),n.getTemplateArgs(),n.getTitle(),n.getContent())[1]).contains("5", "30"));
    }
    @Test void cancellationKeepsUserInputAndLegacyText() {
        Messages.withLocale(Locale.US, () -> {
            assertThat(HistoricalText.cancelReason("ADMIN", "旧中文")).isNotEqualTo("旧中文");
            assertThat(HistoricalText.cancelReason("USER", "我的附言")).isEqualTo("我的附言");
            assertThat(HistoricalText.cancelReason(null, "历史原因")).isEqualTo("历史原因");
            assertThat(HistoricalText.cancelReason("FUTURE", "历史原因")).isEqualTo("历史原因");
        });
    }
    @Test void errorsCarryMessageMetadataSeparatelyFromDomainReasons() {
        var e = new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("reservation.tooShort", 30), "RESERVATION_TOO_SHORT", Map.of("minMinutes",30));
        assertThat(e.getTemplateId()).isEqualTo("reservation.tooShort");
        assertThat(e.getReason()).isEqualTo("RESERVATION_TOO_SHORT");
        assertThat(new BusinessException(ErrorCode.PARAM_INVALID, "custom text").getTemplateId()).isNull();
    }
}
