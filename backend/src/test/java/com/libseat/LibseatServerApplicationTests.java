package com.libseat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@org.springframework.context.annotation.Import(com.libseat.repository.TestcontainersConfig.class)
@SpringBootTest(properties={"spring.docker.compose.enabled=false", "app.scheduling.enabled=false"})
class LibseatServerApplicationTests {

	@Test
	void contextLoads() {
	}

}
