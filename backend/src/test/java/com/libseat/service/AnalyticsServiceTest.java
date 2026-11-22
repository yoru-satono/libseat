package com.libseat.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AnalyticsServiceTest {
    @Test void disabledAnalyticsHasNoFallbackDatasource() {
        var beans=new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        var service=new AnalyticsService(beans.getBeanProvider(javax.sql.DataSource.class),beans.getBeanProvider(org.springframework.transaction.PlatformTransactionManager.class));
        var error=assertThrows(com.libseat.exception.BusinessException.class,service::filters);
        assertEquals("C0002",error.getErrorCode().getCode());
    }
    @Test void ratiosUseSummedCountsAndNullDenominators() {
        var metrics=AnalyticsService.metrics(Map.of("checked_root_count",2L,"no_show_root_count",1L,"usage_seconds",3570L));
        assertEquals(new BigDecimal("0.66666667"),metrics.get("checkinRate"));
        assertEquals(new BigDecimal("0.33333333"),metrics.get("noShowRate"));
        assertEquals(new BigDecimal("59.50000000"),metrics.get("usageMinutes"));
        assertNull(metrics.get("waitlistConversionRate"));
        assertNull(AnalyticsService.metrics(Map.of()).get("checkinRate"));
    }
    @Test void rangesAndControlledDimensionsAreValidated() {
        var first=LocalDate.of(2026,1,1);
        assertDoesNotThrow(() -> AnalyticsService.validate(first,first.plusDays(365),1,"QUIET"));
        assertThrows(RuntimeException.class,() -> AnalyticsService.validate(first,first.plusDays(366),null,null));
        assertThrows(RuntimeException.class,() -> AnalyticsService.validate(first,first.minusDays(1),null,null));
        assertThrows(RuntimeException.class,() -> AnalyticsService.validate(first,first,1,"arbitrary"));
    }
}
