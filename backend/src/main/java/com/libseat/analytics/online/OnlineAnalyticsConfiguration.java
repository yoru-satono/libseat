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
@ConditionalOnProperty(name="analytics.mode",havingValue="online")
public class OnlineAnalyticsConfiguration {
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
    @Bean(name="onlineAnalyticsTransactionManager",defaultCandidate=false)
    @ConditionalOnProperty(name="analytics.enabled",havingValue="true")
    public DataSourceTransactionManager onlineAnalyticsTransactionManager(@Qualifier("onlineAnalyticsDataSource") HikariDataSource source) {
        var tx=new DataSourceTransactionManager(source); tx.setEnforceReadOnly(true); return tx;
    }
    @Bean
    @ConditionalOnProperty(name="analytics.enabled",havingValue="true")
    public OnlineAnalyticsService onlineAnalyticsService(@Qualifier("onlineAnalyticsDataSource") HikariDataSource source,
        @Qualifier("onlineAnalyticsTransactionManager") DataSourceTransactionManager manager, Clock clock,
        AiAnalyticsAccess access, MeterRegistry meters, Environment env) {
        return new OnlineAnalyticsService(source,manager,clock,access::requireAdmin,meters,
            env.getProperty("analytics.small-sample-threshold",Integer.class,20));
    }
}
