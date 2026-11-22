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
}
