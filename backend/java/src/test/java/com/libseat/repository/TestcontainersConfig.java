package com.libseat.repository;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfig {
    @Bean FixtureRows fixtureRows(org.springframework.context.ApplicationContext context) {return new FixtureRows(context); }

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>("postgres:17-alpine")
                .withCreateContainerCmdModifier(cmd -> cmd.withName("libseat-test-business-" + java.util.UUID.randomUUID().toString().substring(0,8)))
                .withInitScript("db/init/01_schema.sql");
    }
}
