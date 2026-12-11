package com.libseat.analytics;

import static org.assertj.core.api.Assertions.*;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class AnalyticsValidationTest {
    @Test void validatesCompleteRangeAndScopeWithoutWarehouse() {
        var day=LocalDate.of(2026,1,1);
        assertThatCode(()->AnalyticsValidation.validate(day,day.plusDays(365),0,"QUIET")).doesNotThrowAnyException();
        assertThatThrownBy(()->AnalyticsValidation.validate(day,day.plusDays(366),null,null)).isInstanceOf(com.libseat.exception.BusinessException.class);
        assertThatThrownBy(()->AnalyticsValidation.validate(day,day.minusDays(1),null,null)).isInstanceOf(com.libseat.exception.BusinessException.class);
        assertThatThrownBy(()->AnalyticsValidation.validate(day,day,40000,null)).isInstanceOf(com.libseat.exception.BusinessException.class);
        assertThatThrownBy(()->AnalyticsValidation.validate(day,day,null,"ANY_SQL")).isInstanceOf(com.libseat.exception.BusinessException.class);
    }
}
