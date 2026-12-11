package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.libseat.ai.analytics.AiAnalyticsAccess;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class OnlineAnalyticsConfigurationTest {
    final ApplicationContextRunner runner=new ApplicationContextRunner()
        .withUserConfiguration(OnlineAnalyticsConfiguration.class)
        .withBean(Clock.class,Clock::systemUTC).withBean(AiAnalyticsAccess.class,()->mock(AiAnalyticsAccess.class))
        .withBean(io.micrometer.core.instrument.MeterRegistry.class,SimpleMeterRegistry::new)
        .withPropertyValues("analytics.url=jdbc:postgresql://127.0.0.1:1/unavailable","analytics.user=fixture","analytics.password=fixture");
    @Test void defaultIsDisabled(){runner.run(c->assertThat(c).doesNotHaveBean("analyticsDataSource").doesNotHaveBean("onlineAnalyticsDataSource"));}
    @Test void onlineIsDefaultWhenEnabled(){runner.withPropertyValues("analytics.enabled=true").run(c->assertThat(c).doesNotHaveBean("analyticsDataSource").hasBean("onlineAnalyticsDataSource"));}
    @Test void onlineHasIndependentNonDefaultBeans(){runner.withPropertyValues("analytics.enabled=true","analytics.mode=online").run(c->{
        assertThat(c).hasSingleBean(OnlineAnalyticsService.class).hasBean("onlineAnalyticsTransactionManager").doesNotHaveBean("analyticsDataSource");
        var pool=c.getBean("onlineAnalyticsDataSource",com.zaxxer.hikari.HikariDataSource.class);
        var observed=c.getBean("onlineAnalyticsObservedDataSource",OnlineAnalyticsDataSource.class);
        assertThat(observed.getTargetDataSource()).isSameAs(pool);
        assertThat(c.getBean("onlineAnalyticsTransactionManager",org.springframework.jdbc.datasource.DataSourceTransactionManager.class).getDataSource()).isSameAs(observed);
        assertThat(pool.getMaximumPoolSize()).isEqualTo(2);assertThat(pool.getConnectionTimeout()).isEqualTo(1000);
        assertThat(((org.springframework.beans.factory.support.AbstractBeanDefinition)c.getBeanFactory().getBeanDefinition("onlineAnalyticsDataSource")).isDefaultCandidate()).isFalse();
    });}
    @Test void emptyCredentialsAndInvalidModeAreRejected(){
        runner.withPropertyValues("analytics.enabled=true","analytics.mode=online","analytics.password=").run(c->assertThat(c).hasFailed());
        runner.withPropertyValues("analytics.mode=offline").run(c->assertThat(c).hasFailed());
        runner.withPropertyValues("analytics.enabled=true","analytics.mode=unexpected").run(c->assertThat(c).hasFailed());
        runner.withPropertyValues("analytics.enabled=true","analytics.mode=online","analytics.small-sample-threshold=0").run(c->assertThat(c).hasFailed());
    }
}
