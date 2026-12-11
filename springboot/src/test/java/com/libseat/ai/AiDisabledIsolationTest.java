package com.libseat.ai;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.exception.BusinessException;
import com.libseat.repository.TestcontainersConfig;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {"spring.docker.compose.enabled=false", "app.scheduling.enabled=false", "ai.enabled=false", "ai.api-key="})
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class AiDisabledIsolationTest {
    @Autowired AiService ai;
    @Autowired ObjectProvider<AiGateway> gateway;
    @Autowired UserMapper users;

    @Test void disabledAiNeedsNoCredentialsAndBusinessPersistenceStillWorks() {
        assertFalse(ai.enabled());
        assertNull(gateway.getIfAvailable());
        assertEquals(0, users.selectCount(null));
        assertEquals("C0002", assertThrows(BusinessException.class, () -> ai.create(UUID.randomUUID())).getErrorCode().getCode());
        assertEquals(0, users.selectCount(null));
    }
}
