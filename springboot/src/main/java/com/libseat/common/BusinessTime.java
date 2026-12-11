package com.libseat.common;
import java.time.*;
import org.springframework.beans.factory.annotation.Autowired;
public abstract class BusinessTime {
    @Autowired protected Clock clock = Clock.system(ZoneId.of("Asia/Shanghai"));
    public LocalDateTime now() { return LocalDateTime.now(clock); }
    public OffsetDateTime timestamp() { return OffsetDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.MICROS); }
    public LocalDate today() { return LocalDate.now(clock); }
    public static LocalDateTime ceilMinute(LocalDateTime value) {
        var minute = value.withSecond(0).withNano(0);
        return value.equals(minute) ? minute : minute.plusMinutes(1);
    }
}
