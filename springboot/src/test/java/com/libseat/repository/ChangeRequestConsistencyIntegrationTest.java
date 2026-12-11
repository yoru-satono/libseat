package com.libseat.repository;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.dto.admin.HandleChangeRequestRequest;
import com.libseat.dto.user.ChangeFieldRequest;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.service.AdminService;
import com.libseat.service.EmailService;
import com.libseat.service.UserService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ChangeRequestConsistencyIntegrationTest extends RepositoryTestBase {
    @Autowired FixtureRows fixtures;
    @Autowired UserService profiles;
    @Autowired AdminService admin;
    @Autowired UserMapper users;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @MockitoBean EmailService email;
    TransactionTemplate tx;
    UUID userId, reviewerId;

    @BeforeEach void seed() {
        tx = new TransactionTemplate(manager);
        tx.executeWithoutResult(s -> {
            userId = createUser(UserRole.STUDENT);
            reviewerId = createUser(UserRole.ADMIN);
        });
    }

    UUID createUser(UserRole role) {
        var user = new UserRow();
        user.setUserNo(UUID.randomUUID().toString().substring(0, 18));
        user.setRealName("Before");
        user.setEmail(UUID.randomUUID() + "@example.test");
        user.setPasswordHash("unused-in-service-test");
        user.setRole(role); user.setStatus(UserStatus.ACTIVE);
        return fixtures.insert(user).getId();
    }

    @AfterEach void cleanup() {
        tx.executeWithoutResult(s -> {
            jdbc.update("delete from audit_logs where admin_id=?", reviewerId);
            jdbc.update("delete from user_change_requests where user_id in (?,?)", userId, reviewerId);
            jdbc.update("delete from users where user_id in (?,?)", userId, reviewerId);
        });
    }

    ChangeFieldRequest change(String field, String value) {
        var req = new ChangeFieldRequest(); req.setFieldName(field); req.setNewValue(value); return req;
    }

    @RepeatedTest(3)
    void fiveConcurrentSubmissionsHaveOneWinnerOnSeparateConnections() throws Exception {
        var start = new CyclicBarrier(5);
        var connections = ConcurrentHashMap.<Integer>newKeySet();
        try (var pool = Executors.newFixedThreadPool(5)) {
            var futures = new ArrayList<Future<String>>();
            for (int i = 0; i < 5; i++) {
                int candidate = i;
                futures.add(pool.submit(() -> {
                    try {
                        return tx.execute(s -> {
                            // Exercise a user already managed before acquiring the service lock.
                            users.findById(userId).orElseThrow();
                            connections.add(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                            try { start.await(10, TimeUnit.SECONDS); }
                            catch (Exception e) { throw new RuntimeException(e); }
                            profiles.createChangeRequest(userId, change("department", "Candidate-" + candidate));
                            return "00000";
                        });
                    } catch (BusinessException e) {
                        return e.getErrorCode().getCode();
                    }
                }));
            }
            var results = new ArrayList<String>();
            for (var future : futures) results.add(future.get(20, TimeUnit.SECONDS));
            assertThat(connections).hasSize(5);
            assertThat(Collections.frequency(results, "00000")).isEqualTo(1);
            assertThat(Collections.frequency(results, "A0400")).isEqualTo(4);
        }
        assertThat(pendingCount()).isEqualTo(1);
    }

    long pendingCount() {
        return jdbc.queryForObject("select count(*) from user_change_requests where user_id=? and status='PENDING'", Long.class, userId);
    }

    @Test void differentFieldsRemainIndependent() {
        profiles.createChangeRequest(userId, change("realName", "After"));
        profiles.createChangeRequest(userId, change("department", "Department"));
        assertThat(pendingCount()).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(value = ChangeRequestStatus.class, names = {"APPROVED", "REJECTED"})
    void resolvedRequestAllowsAnotherSubmission(ChangeRequestStatus action) {
        var first = profiles.createChangeRequest(userId, change("department", "First"));
        assertThat(first.oldValue()).isNull();
        var review = new HandleChangeRequestRequest(); review.setAction(action);
        admin.handleChangeRequest(first.id(), reviewerId, review);
        var next = profiles.createChangeRequest(userId, change("department", "Second"));
        assertThat(next.id()).isNotEqualTo(first.id());
        assertThat(next.oldValue()).isEqualTo(action == ChangeRequestStatus.APPROVED ? "First" : null);
        assertThat(pendingCount()).isEqualTo(1);
    }

    @Test void refreshesOldValueAfterAnotherCommittedProfileChange() {
        tx.executeWithoutResult(s -> {
            assertThat(users.findById(userId).orElseThrow().getDepartment()).isNull();
            var independent = new TransactionTemplate(manager);
            independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            independent.executeWithoutResult(other -> jdbc.update("update users set department='Committed' where user_id=?", userId));
            var response = profiles.createChangeRequest(userId, change("department", "Next"));
            assertThat(response.oldValue()).isEqualTo("Committed");
        });
    }

    void insert(String state) {
        jdbc.update("insert into user_change_requests(user_id,field_name,new_value,status) values (?,'department','Direct',?::change_req_status)", userId, state);
    }

    @Test void databaseRejectsDuplicatePendingEvenWithoutTheServiceLock() {
        tx.executeWithoutResult(s -> insert("PENDING"));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> insert("PENDING")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_user_change_requests_pending");
        assertThat(pendingCount()).isEqualTo(1);
    }

    @Test void databaseAllowsResolvedHistoryAlongsideOnePending() {
        tx.executeWithoutResult(s -> {
            insert("APPROVED"); insert("APPROVED"); insert("REJECTED"); insert("REJECTED"); insert("PENDING");
        });
        assertThat(pendingCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from user_change_requests where user_id=?", Long.class, userId)).isEqualTo(5);
    }
}
