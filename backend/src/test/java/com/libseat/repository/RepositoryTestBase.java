package com.libseat.repository;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Import(TestcontainersConfig.class)
@Transactional("legacyJpaTransactionManager")
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.docker.compose.enabled=false",
        "app.scheduling.enabled=false",
        "spring.mail.host=localhost",
        "spring.mail.port=1025"
})
abstract class RepositoryTestBase {
}
