package com.libseat.service;

import com.libseat.exception.BusinessException;
import com.libseat.repository.TestcontainersConfig;
import com.libseat.repository.UserRepository;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false",
    "analytics.enabled=true","analytics.url=jdbc:postgresql://127.0.0.1:1/unavailable",
    "analytics.user=test-reader","analytics.password=test-only"})
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class AnalyticsIsolationTest {
    @Autowired UserRepository users;
    @Autowired AnalyticsService analytics;
    @Autowired com.libseat.analytics.AnalyticsFacade facade;
    @Autowired com.libseat.ai.analytics.AiAnalyticsTools tools;
    @Autowired @Qualifier("dataSource") DataSource business;
    @Autowired @Qualifier("analyticsDataSource") DataSource warehouse;

    @Test void unavailableAnalyticsDoesNotReplaceJpaOrBreakBusinessStartup() throws Exception {
        assertNotSame(business,warehouse);
        assertEquals(0,users.count());
        try (var conn=business.getConnection()) { assertTrue(conn.isValid(2)); }
        BusinessException error=assertThrows(BusinessException.class,analytics::filters);
        assertEquals("C0002",error.getErrorCode().getCode());
        assertEquals(0,users.count());
    }
    @Test void offlineExplicitlyRejectsNewMetricsAndProcessWithoutReadingAnotherSource() {
        var admin=new com.libseat.entity.User();var id=java.util.UUID.randomUUID().toString();
        admin.setUserNo(id.substring(0,18));admin.setRealName("fixture");admin.setEmail(id+"@example.test");admin.setPasswordHash("fixture");
        admin.setRole(com.libseat.entity.UserRole.ADMIN);admin.setStatus(com.libseat.entity.UserStatus.ACTIVE);users.saveAndFlush(admin);
        try {
            var day=java.time.LocalDate.of(2026,11,19);
            var error=assertThrows(BusinessException.class,()->facade.waitlistProcess(admin.getId(),new com.libseat.analytics.online.OnlineAnalytics.Query(day,day,null,null,null)));
            assertEquals("ANALYTICS_ONLINE_ONLY",error.getReason());
            for(var metric:java.util.List.of(com.libseat.ai.analytics.AiAnalyticsTools.Metric.CHECKED_IN_USERS,com.libseat.ai.analytics.AiAnalyticsTools.Metric.USAGE_MINUTES_PER_CHECKED_IN_USER,com.libseat.ai.analytics.AiAnalyticsTools.Metric.ROOT_CANCELLATION_RATE)) {
                var rejected=assertThrows(BusinessException.class,()->tools.query(admin.getId(),new com.libseat.ai.analytics.AiAnalyticsTools.Query(day,day,null,null,null,metric,null,null)));
                assertEquals("ANALYTICS_ONLINE_ONLY",rejected.getReason());
            }
        } finally { users.deleteById(admin.getId()); }
    }

}
