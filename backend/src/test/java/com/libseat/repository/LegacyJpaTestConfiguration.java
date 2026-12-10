package com.libseat.repository;

/** Historical JPA fixtures only. Production transactions use the JDBC manager. */
@org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
@org.springframework.data.jpa.repository.config.EnableJpaRepositories(basePackages="com.libseat.repository", transactionManagerRef="legacyJpaTransactionManager")
public class LegacyJpaTestConfiguration {
    @org.springframework.context.annotation.Bean(name="legacyJpaTransactionManager", defaultCandidate=false)
    public org.springframework.orm.jpa.JpaTransactionManager legacy(jakarta.persistence.EntityManagerFactory factory) {
        return new org.springframework.orm.jpa.JpaTransactionManager(factory);
    }
    @org.springframework.context.annotation.Bean(name="legacyFixtureTransaction", defaultCandidate=false)
    public org.springframework.transaction.support.TransactionTemplate fixtures(
            @org.springframework.beans.factory.annotation.Qualifier("legacyJpaTransactionManager") org.springframework.transaction.PlatformTransactionManager manager) {
        return new org.springframework.transaction.support.TransactionTemplate(manager);
    }
}
