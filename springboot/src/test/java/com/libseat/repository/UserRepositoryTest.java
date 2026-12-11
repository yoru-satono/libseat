package com.libseat.repository;


import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.entity.UserRole;
import com.libseat.entity.UserStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class UserRepositoryTest extends RepositoryTestBase {
    @Autowired FixtureRows fixtures;

    @Autowired
    private UserMapper userRepository;

    private UserRow student;
    private UserRow admin;

    @BeforeEach
    void setUp() {
        student = fixtures.insert(user("S001", "wang@test.com", UserRole.STUDENT, UserStatus.ACTIVE));
        admin   = fixtures.insert(user("A001", "admin@test.com", UserRole.ADMIN, UserStatus.ACTIVE));
        fixtures.insert(user("S002", "li@test.com", UserRole.STUDENT, UserStatus.INACTIVE));
    }

    @Test
    void findByUserNo_existingNo_returnsUser() {
        assertThat(userRepository.findByUserNo("S001"))
                .isPresent()
                .hasValueSatisfying(u -> assertThat(u.getEmail()).isEqualTo("wang@test.com"));
    }

    @Test
    void findByUserNo_unknownNo_returnsEmpty() {
        assertThat(userRepository.findByUserNo("NONE")).isEmpty();
    }

    @Test
    void findByEmail_existingEmail_returnsUser() {
        assertThat(userRepository.findByEmail("admin@test.com"))
                .isPresent()
                .hasValueSatisfying(u -> assertThat(u.getRole()).isEqualTo(UserRole.ADMIN));
    }

    @Test
    void existsByEmail_existing_returnsTrue() {
        assertThat(userRepository.existsByEmail("wang@test.com")).isTrue();
    }

    @Test
    void existsByEmail_unknown_returnsFalse() {
        assertThat(userRepository.existsByEmail("nobody@test.com")).isFalse();
    }

    @Test
    void existsByUserNo_existing_returnsTrue() {
        assertThat(userRepository.existsByUserNo("S001")).isTrue();
    }

    @Test
    void findByRoleAndStatus_returnsMatchingUsers() {
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserRow> result = userRepository.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserRow>(1,10),com.baomidou.mybatisplus.core.toolkit.Wrappers.<UserRow>lambdaQuery().eq(UserRow::getRole,UserRole.STUDENT).eq(UserRow::getStatus,UserStatus.ACTIVE));

        assertThat(result.getTotal()).isEqualTo(1);
        assertThat(result.getRecords().get(0).getUserNo()).isEqualTo("S001");
    }

    @Test
    void findByRole_returnsAllMatchingRole() {
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserRow> result = userRepository.selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<UserRow>(1,10),com.baomidou.mybatisplus.core.toolkit.Wrappers.<UserRow>lambdaQuery().eq(UserRow::getRole,UserRole.STUDENT));
        assertThat(result.getTotal()).isEqualTo(2);
    }

    // ---- helper ----

    private UserRow user(String userNo, String email, UserRole role, UserStatus status) {
        UserRow u = new UserRow();
        u.setUserNo(userNo);
        u.setRealName("测试用户");
        u.setPasswordHash("$2a$10$hash");
        u.setEmail(email);
        u.setRole(role);
        u.setStatus(status);
        return u;
    }
}
