package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;

import com.libseat.common.ErrorCode;
import com.libseat.dto.admin.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdminServiceTest {

    @Mock com.libseat.persistence.query.AccountQueries accounts;
    @Mock com.libseat.persistence.query.ActivityQueries activity;
    @Mock com.libseat.persistence.query.CatalogQueries catalog;


    @Mock UserMapper userRepository;
    @Mock ReservationMapper reservationRepository;
    @Mock UserChangeRequestMapper changeRequestRepository;
    @Mock SystemRulesMapper systemRulesRepository;
    @Mock AuditLogMapper auditLogRepository;
    @Mock PasswordEncoder passwordEncoder;
    @Mock jakarta.persistence.EntityManager em;
    @InjectMocks AdminService adminService;

    private UserRow user;
    private UserRow admin;
    private UUID userId, adminId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        adminId = UUID.randomUUID();

        user = buildUser(userId, UserRole.STUDENT);
        admin = buildUser(adminId, UserRole.ADMIN);

        lenient().when(userRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,UserRow> inserted_userRepository=new java.util.HashMap<>();
        lenient().when(userRepository.insert(any(UserRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,UserRow.class);inserted_userRepository.put(row.getId(),row);return 1;});
        lenient().when(userRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_userRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==UserRow.class).map(f->{try{f.setAccessible(true);return (UserRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(userRepository.lockById(any())).thenAnswer(inv->userRepository.findById(inv.getArgument(0)));
        lenient().when(reservationRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,ReservationRow> inserted_reservationRepository=new java.util.HashMap<>();
        lenient().when(reservationRepository.insert(any(ReservationRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,ReservationRow.class);inserted_reservationRepository.put(row.getId(),row);return 1;});
        lenient().when(reservationRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_reservationRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==ReservationRow.class).map(f->{try{f.setAccessible(true);return (ReservationRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(reservationRepository.lockById(any())).thenAnswer(inv->reservationRepository.findById(inv.getArgument(0)));
        lenient().when(changeRequestRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,UserChangeRequestRow> inserted_changeRequestRepository=new java.util.HashMap<>();
        lenient().when(changeRequestRepository.insert(any(UserChangeRequestRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,UserChangeRequestRow.class);inserted_changeRequestRepository.put(row.getId(),row);return 1;});
        lenient().when(changeRequestRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_changeRequestRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==UserChangeRequestRow.class).map(f->{try{f.setAccessible(true);return (UserChangeRequestRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(changeRequestRepository.lockById(any())).thenAnswer(inv->changeRequestRepository.findById(inv.getArgument(0)));
        lenient().when(systemRulesRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,SystemRulesRow> inserted_systemRulesRepository=new java.util.HashMap<>();
        lenient().when(systemRulesRepository.insert(any(SystemRulesRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,SystemRulesRow.class);inserted_systemRulesRepository.put(row.getId(),row);return 1;});
        lenient().when(systemRulesRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_systemRulesRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==SystemRulesRow.class).map(f->{try{f.setAccessible(true);return (SystemRulesRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
        lenient().when(auditLogRepository.update(any(),any())).thenReturn(1);
        java.util.Map<Object,AuditLogRow> inserted_auditLogRepository=new java.util.HashMap<>();
        lenient().when(auditLogRepository.insert(any(AuditLogRow.class))).thenAnswer(inv->{var row=inv.getArgument(0,AuditLogRow.class);inserted_auditLogRepository.put(row.getId(),row);return 1;});
        lenient().when(auditLogRepository.findById(any())).thenAnswer(inv->Optional.ofNullable(inserted_auditLogRepository.get(inv.getArgument(0))).or(()->java.util.Arrays.stream(getClass().getDeclaredFields()).filter(f->f.getType()==AuditLogRow.class).map(f->{try{f.setAccessible(true);return (AuditLogRow)f.get(this);}catch(Exception e){throw new RuntimeException(e);}}).filter(java.util.Objects::nonNull).filter(row->java.util.Objects.equals(row.getId(),inv.getArgument(0))).findFirst()));
}

    @Test
    void listUsers_noFilter_returnsPage() {
        when(accounts.users(null,null,null,1,20)).thenReturn(com.libseat.dto.PageResult.of(List.of(adminService.toAdminUser(user)),1,1,20));
        var result=adminService.listUsers(null,null,1,20);assertThat(result.items()).hasSize(1);assertThat(result.items().getFirst().userNo()).isEqualTo("S001");verify(accounts).users(null,null,null,1,20);
    }

    @Test
    void getUser_success() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        AdminUserResponse resp = adminService.getUser(userId);
        assertThat(resp.id()).isEqualTo(userId);
    }

    @Test
    void updateUser_unlockAndResetFailedCount() {
        user.setLockedUntil(java.time.OffsetDateTime.now().plusHours(1));
        user.setFailedLoginCount((short) 5);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));

        UpdateUserRequest req = new UpdateUserRequest(); req.setStatus(UserStatus.ACTIVE);
        adminService.updateUser(adminId, userId, req);

        assertThat(user.getLockedUntil()).isNull();
        assertThat(user.getFailedLoginCount()).isEqualTo((short) 0);
        verify(auditLogRepository).insert(argThat((AuditLogRow l) -> "UPDATE_USER".equals(l.getActionType())));
    }

    @Test
    void handleChangeRequest_approve_appliesChange() {
        UserChangeRequestRow cr = new UserChangeRequestRow();
        cr.setId(UUID.randomUUID()); cr.setUserId(user.getId());
        cr.setFieldName("realName"); cr.setOldValue("张三"); cr.setNewValue("李四");
        cr.setStatus(ChangeRequestStatus.PENDING);

        when(changeRequestRepository.findById(cr.getId())).thenReturn(Optional.of(cr));
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));

        HandleChangeRequestRequest req = new HandleChangeRequestRequest();
        req.setAction(ChangeRequestStatus.APPROVED);

        var resp = adminService.handleChangeRequest(cr.getId(), adminId, req);

        assertThat(resp.status()).isEqualTo(ChangeRequestStatus.APPROVED);
        assertThat(user.getRealName()).isEqualTo("李四");
        verify(auditLogRepository).insert(argThat((AuditLogRow l) -> "HANDLE_CHANGE_REQUEST".equals(l.getActionType())));
    }

    @Test
    void handleChangeRequest_alreadyHandled_throws() {
        UserChangeRequestRow cr = new UserChangeRequestRow();
        cr.setId(UUID.randomUUID()); cr.setUserId(user.getId());
        cr.setFieldName("realName"); cr.setStatus(ChangeRequestStatus.APPROVED);

        when(changeRequestRepository.findById(cr.getId())).thenReturn(Optional.of(cr));

        HandleChangeRequestRequest req = new HandleChangeRequestRequest();
        req.setAction(ChangeRequestStatus.REJECTED);
        assertThatThrownBy(() -> adminService.handleChangeRequest(cr.getId(), adminId, req))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.PARAM_INVALID);
    }

    @Test
    void updateSystemRules_updatesFieldsAndWritesAuditLog() {
        SystemRulesRow existing = new SystemRulesRow();
        existing.setOpenTimeStart(LocalTime.of(7, 0));
        existing.setOpenTimeEnd(LocalTime.of(22, 0));
        existing.setAdvanceDaysMax((short) 7);
        existing.setSingleMinMinutes((short) 30);
        existing.setSingleMaxHours((short) 4);
        existing.setDailyMaxHours((short) 8);
        existing.setCheckinEarlyMinutes((short) 10);
        existing.setCheckinLateMinutes((short) 15);
        existing.setNoShowThreshold((short) 3);
        existing.setSuspendDays((short) 7);
        when(systemRulesRepository.findByLibraryIsNull()).thenReturn(Optional.of(existing));
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));

        UpdateSystemRulesRequest req = new UpdateSystemRulesRequest();
        req.setOpenTimeStart(LocalTime.of(8, 0));
        req.setOpenTimeEnd(LocalTime.of(21, 0));
        req.setAdvanceDaysMax((short) 3);
        req.setSingleMinMinutes((short) 60);
        req.setSingleMaxHours((short) 3);
        req.setDailyMaxHours((short) 6);
        req.setCheckinEarlyMinutes((short) 5);
        req.setCheckinLateMinutes((short) 10);
        req.setNoShowThreshold((short) 2);
        req.setSuspendDays((short) 14);

        SystemRulesResponse resp = adminService.updateSystemRules(adminId, req);

        assertThat(resp.openTimeStart()).isEqualTo(LocalTime.of(8, 0));
        assertThat(resp.advanceDaysMax()).isEqualTo((short) 3);
        verify(auditLogRepository).insert(argThat((AuditLogRow l) -> "UPDATE_SYSTEM_RULES".equals(l.getActionType())));
    }

    @Test
    void getSystemRules_success() {
        var expected=adminService.toRulesResponse(new SystemRulesRow());when(catalog.rules(null)).thenReturn(expected);
        assertThat(adminService.getSystemRules().openTimeStart()).isEqualTo(LocalTime.of(7,0));verify(catalog).rules(null);
    }

    // ── listAuditLogs ─────────────────────────────────────────────────────

    @Test
    void listAuditLogs_noFilter_returnsPage() {
        var expected=com.libseat.dto.PageResult.of(List.of(adminService.toAuditLogResponse(buildAuditLog())),1,1,20);
        when(activity.audit(null,null,null,null,null,1,20)).thenReturn(expected);
        var result=adminService.listAuditLogs(null,null,null,null,null,1,20);assertThat(result.items()).hasSize(1);assertThat(result.items().getFirst().actionType()).isEqualTo("UPDATE_USER");assertThat(result.items().getFirst().adminName()).isEqualTo("张三");
    }

    @Test
    void listAuditLogs_withFilters_delegatesToQueries() {
        var from=OffsetDateTime.now().minusDays(7);var to=OffsetDateTime.now();
        when(activity.audit(adminId,"user",userId.toString(),from,to,1,20)).thenReturn(com.libseat.dto.PageResult.of(List.of(),0,1,20));
        assertThat(adminService.listAuditLogs(adminId,"user",userId.toString(),from,to,1,20).total()).isZero();verify(activity).audit(adminId,"user",userId.toString(),from,to,1,20);
    }

    private AuditLogRow buildAuditLog() {
        AuditLogRow log = new AuditLogRow();
        log.setAdminId(admin.getId());
        log.setActionType("UPDATE_USER");
        log.setTargetType("user");
        log.setTargetId(userId.toString());
        log.setDetail(Map.of("status", "ACTIVE"));
        return log;
    }

    private UserRow buildUser(UUID id, UserRole role) {
        UserRow u = new UserRow();
        u.setId(id); u.setUserNo("S001"); u.setRealName("张三");
        u.setEmail("a@b.com"); u.setRole(role);
        u.setStatus(UserStatus.ACTIVE);
        u.setFailedLoginCount((short) 0); u.setNoShowCount((short) 0);
        return u;
    }
}
