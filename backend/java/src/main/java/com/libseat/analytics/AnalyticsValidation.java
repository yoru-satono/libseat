package com.libseat.analytics;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import com.libseat.common.*;
import com.libseat.exception.BusinessException;
public final class AnalyticsValidation {
    public static void validate(LocalDate from, LocalDate to, Integer floor, String area) {
        if (from == null || to == null || ChronoUnit.DAYS.between(from,to) < 0 || ChronoUnit.DAYS.between(from,to) >= 366
                || (floor != null && (floor < Short.MIN_VALUE || floor > Short.MAX_VALUE))
                || (area != null && !Set.of("QUIET","DISCUSSION","COMPUTER").contains(area)))
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("analyticsService.message3"));
    }
}
