package com.libseat.ai.analytics;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.libseat.analytics.AnalyticsFacade;
import com.libseat.analytics.online.OnlineAnalytics;
import com.libseat.analytics.online.OnlineAnalyticsService;
import com.libseat.service.AnalyticsService;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

class TrendToolTest {
    @Test void defaultIsSevenCompleteDaysAndUsesSameScopeAndMetric(){
        var legacy=mock(AnalyticsService.class);var access=mock(AiAnalyticsAccess.class);var facade=mock(AnalyticsFacade.class);
        var owner=UUID.randomUUID();var library=UUID.randomUUID();
        var tools=new AiAnalyticsTools(legacy,access,Clock.fixed(Instant.parse("2026-11-23T02:00:00Z"),ZoneId.of("Asia/Shanghai")));tools.setFacade(facade);
        tools.trends(owner,new AiAnalyticsTools.TrendQuery(null,null,library,0,"QUIET",AiAnalyticsTools.Metric.CHECKED_IN_USERS));
        verify(facade).trends(owner,new OnlineAnalytics.Query(LocalDate.of(2026,11,16),LocalDate.of(2026,11,22),library,0,"QUIET"),OnlineAnalytics.Metric.CHECKED_IN_USERS);
        verifyNoInteractions(legacy);
    }
    @Test void offlineTrendAndModernReportAreExplicitlyRejectedWithoutQueryingEitherSource(){
        var beans=new DefaultListableBeanFactory();var legacy=mock(AnalyticsService.class);var access=mock(AiAnalyticsAccess.class);var owner=UUID.randomUUID();
        var facade=new AnalyticsFacade(legacy,beans.getBeanProvider(OnlineAnalyticsService.class),beans.getBeanProvider(AiAnalyticsTools.class),access,new MockEnvironment().withProperty("analytics.mode","offline"));
        var day=LocalDate.of(2026,11,16);
        assertThatThrownBy(()->facade.trends(owner,new OnlineAnalytics.Query(day,day,null,null,null),OnlineAnalytics.Metric.CHECKED_IN_USERS)).isInstanceOfSatisfying(com.libseat.exception.BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_ONLINE_ONLY"));
        assertThatThrownBy(()->facade.reportV2(owner,day,null,null,null)).isInstanceOfSatisfying(com.libseat.exception.BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_ONLINE_ONLY"));
        verify(access,times(2)).requireAdmin(owner);verifyNoInteractions(legacy);
    }
}
