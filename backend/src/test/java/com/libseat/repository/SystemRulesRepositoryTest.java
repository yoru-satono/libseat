package com.libseat.repository;



import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SystemRulesRepositoryTest extends RepositoryTestBase {
    @Autowired FixtureRows fixtures;

    @Autowired SystemRulesMapper systemRulesRepository;
    @Autowired LibraryMapper     libraryRepository;

    @Test
    void findByLibraryIsNull_returnsGlobalRule() {
        // 01_schema.sql 中已 INSERT 一条全局规则
        assertThat(systemRulesRepository.findByLibraryIsNull()).isPresent();
    }

    @Test
    void findByLibraryId_libraryRuleExists_returnsRule() {
        LibraryRow lib = fixtures.insert(library());
        SystemRulesRow rule = new SystemRulesRow();
        rule.setLibraryId(lib.getId());
        rule.setAdvanceDaysMax((short) 3);
        fixtures.insert(rule);

        assertThat(systemRulesRepository.findByLibraryId(lib.getId()))
                .isPresent()
                .hasValueSatisfying(r -> assertThat(r.getAdvanceDaysMax()).isEqualTo((short) 3));
    }

    @Test
    void findByLibraryId_noLibraryRule_returnsEmpty() {
        assertThat(systemRulesRepository.findByLibraryId(UUID.randomUUID())).isEmpty();
    }

    private LibraryRow library() {
        LibraryRow l = new LibraryRow();
        l.setName("分馆");
        l.setAddress("测试路");
        return l;
    }
}
