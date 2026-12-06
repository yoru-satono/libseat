package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import com.libseat.repository.*;
import com.libseat.service.AnalyticsService;
import com.libseat.exception.BusinessException;

@SpringBootTest(properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","ai.enabled=false","ai.knowledge.enabled=false",
    "analytics.enabled=true","analytics.mode=online","analytics.url=jdbc:postgresql://127.0.0.1:1/unavailable",
    "analytics.user=fixture","analytics.password=fixture"})
@ActiveProfiles("prod") @Import(TestcontainersConfig.class)
class OnlineModeIsolationTest {
    @Autowired UserRepository users;
    @Autowired @Qualifier("dataSource") DataSource business;
    @Autowired @Qualifier("onlineAnalyticsDataSource") DataSource online;
    @Autowired AnalyticsService legacy;
    @Autowired OnlineAnalyticsService kernel;
    @Test void onlinePoolDoesNotReplaceJpaAndOldAdaptersCannotQueryBusinessAsWarehouse() throws Exception {
        assertThat(business).isNotSameAs(online);assertThat(kernel).isNotNull();assertThat(users.count()).isZero();
        try(var connection=business.getConnection()){assertThat(connection.isValid(2)).isTrue();}
        assertThatThrownBy(legacy::filters).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getErrorCode().getCode()).isEqualTo("C0002"));
        assertThat(users.count()).isZero();
    }
}
