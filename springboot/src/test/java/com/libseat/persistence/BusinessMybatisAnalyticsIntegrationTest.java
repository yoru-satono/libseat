package com.libseat.persistence;

import org.springframework.test.context.TestPropertySource;

/** Repeats all persistence guarantees with the independent analytics reader enabled. */
@TestPropertySource(properties="analytics.enabled=true")
class BusinessMybatisAnalyticsIntegrationTest extends BusinessMybatisIntegrationTest {}
