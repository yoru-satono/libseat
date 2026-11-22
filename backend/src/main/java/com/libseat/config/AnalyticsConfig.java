package com.libseat.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "analytics.enabled", havingValue = "true")
public class AnalyticsConfig {
    // Non-default candidates preserve Boot's business datasource/JPA auto-configuration.
    @Bean(name = "analyticsDataSource", defaultCandidate = false, destroyMethod = "close")
    public HikariDataSource analyticsDataSource(Environment env) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(env.getRequiredProperty("analytics.url"));
        config.setUsername(env.getRequiredProperty("analytics.user"));
        config.setPassword(env.getRequiredProperty("analytics.password"));
        config.setPoolName("libseat-analytics");
        config.setMaximumPoolSize(2);
        config.setMinimumIdle(0);
        config.setConnectionTimeout(3000);
        config.setValidationTimeout(1000);
        config.setInitializationFailTimeout(-1);
        config.setReadOnly(true);
        return new HikariDataSource(config);
    }

    @Bean(name = "analyticsTransactionManager", defaultCandidate = false)
    public DataSourceTransactionManager analyticsTransactionManager(@Qualifier("analyticsDataSource") DataSource source) {
        return new DataSourceTransactionManager(source);
    }
}
