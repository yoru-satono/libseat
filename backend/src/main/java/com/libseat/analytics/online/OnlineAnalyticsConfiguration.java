package com.libseat.analytics.online;

import com.libseat.ai.analytics.AiAnalyticsAccess;
import com.zaxxer.hikari.*;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

@Configuration(proxyBeanMethods=false)

public class OnlineAnalyticsConfiguration {
    @org.springframework.beans.factory.annotation.Autowired
    public OnlineAnalyticsConfiguration(Environment env){if(!"online".equals(env.getProperty("analytics.mode","online")))throw new IllegalArgumentException("Only analytics.mode=online is supported");}
    public OnlineAnalyticsConfiguration(){}
    @Bean(name="onlineAnalyticsDataSource",defaultCandidate=false,destroyMethod="close")
    @ConditionalOnProperty(name="analytics.enabled",havingValue="true")
    public HikariDataSource onlineAnalyticsDataSource(Environment env) {
        var c=new HikariConfig();
        c.setJdbcUrl(required(env,"analytics.url")); c.setUsername(required(env,"analytics.user"));
        c.setPassword(required(env,"analytics.password")); c.setPoolName("libseat-online-analytics");
        c.setMaximumPoolSize(2); c.setMinimumIdle(0); c.setConnectionTimeout(1000); c.setValidationTimeout(500);
        c.setInitializationFailTimeout(-1); c.setReadOnly(true);
        c.setConnectionInitSql("SET statement_timeout = '5s'; SET jit=off; SET plan_cache_mode=force_custom_plan; SET work_mem='32MB'");
        return new HikariDataSource(c);
    }
    private static String required(Environment e,String key) {
        String value=e.getRequiredProperty(key);
        if(value.isBlank()) throw new IllegalArgumentException("Missing "+key);
        return value;
    }
    @Bean(name="onlineAnalyticsObservedDataSource",defaultCandidate=false,destroyMethod="")
    @ConditionalOnProperty(name="analytics.enabled",havingValue="true")
    OnlineAnalyticsDataSource observedDataSource(@Qualifier("onlineAnalyticsDataSource") HikariDataSource source) {
        return new OnlineAnalyticsDataSource(source);
    }
    @Bean
    @ConditionalOnProperty(name="analytics.enabled",havingValue="true")
    OnlineAnalyticsDiagnostics onlineAnalyticsDiagnostics(MeterRegistry meters,org.springframework.context.ApplicationEventPublisher events) {
        return new OnlineAnalyticsDiagnostics(meters,events::publishEvent);
    }
    @Bean(name="onlineAnalyticsTransactionManager",defaultCandidate=false)
    @ConditionalOnProperty(name="analytics.enabled",havingValue="true")
    public DataSourceTransactionManager onlineAnalyticsTransactionManager(@Qualifier("onlineAnalyticsObservedDataSource") OnlineAnalyticsDataSource source) {
        var tx=new DataSourceTransactionManager(source); tx.setEnforceReadOnly(true); return tx;
    }
    @Bean
    @ConditionalOnProperty(name="analytics.enabled",havingValue="true")
    public OnlineAnalyticsService onlineAnalyticsService(@Qualifier("onlineAnalyticsObservedDataSource") OnlineAnalyticsDataSource source,
        @Qualifier("onlineAnalyticsTransactionManager") DataSourceTransactionManager manager, Clock clock,
        AiAnalyticsAccess access, MeterRegistry meters, Environment env, OnlineAnalyticsDiagnostics diagnostics) {
        return new OnlineAnalyticsService(source,manager,clock,access::requireAdmin,meters,
            env.getProperty("analytics.small-sample-threshold",Integer.class,20),diagnostics);
    }
}
