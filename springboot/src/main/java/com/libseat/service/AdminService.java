package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.WriteSupport;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

import com.libseat.common.Messages;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.UUID;

import com.libseat.dto.PageResult;
import com.libseat.dto.admin.*;
import com.libseat.entity.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class AdminService extends com.libseat.common.BusinessTime {
    private final com.libseat.persistence.query.CatalogQueries catalog;

    private final com.libseat.persistence.query.ReservationQueries reservationReads;

    private final com.libseat.persistence.query.ActivityQueries activity;

    private final com.libseat.persistence.query.AccountQueries accounts;

    private final UserMapper userRepository;
    private final SeatMapper seatRepository;
    private final ReservationMapper reservationRepository;
    private final UserChangeRequestMapper changeRequestRepository;
    private final SystemRulesMapper systemRulesRepository;
    private final AuditLogMapper auditLogRepository;
    private final PasswordEncoder passwordEncoder;
    @org.springframework.beans.factory.annotation.Autowired private ReservationService booking;
    @org.springframework.beans.factory.annotation.Autowired private LibraryMapper libraries;


    // ── 用户管理 ───────────────────────────────────────────────────────────

    public PageResult<AdminUserResponse> listUsers(UserRole role, UserStatus status, int page, int pageSize) {
        return accounts.users(role,status,null,page,pageSize);
    }

    public PageResult<AdminUserResponse> listUsers(UserRole role, UserStatus status, String keyword, int page, int size) {
        return accounts.users(role,status,keyword,page,size);
    }

    public AdminUserResponse getUser(UUID userId) {
        return toAdminUser(findUser(userId));
    }

    @Transactional
    public AdminUserResponse updateUser(UUID adminId, UUID userId, UpdateUserRequest req) {
        UserRow user = findUser(userId);

        Map<String, Object> before = Map.of(
                "role", user.getRole(), "status", user.getStatus(),
                "noShowCount", user.getNoShowCount());

        if (req.getRole() != null) user.setRole(req.getRole());
        if (req.getStatus() != null) {
            user.setStatus(req.getStatus());
            if (req.getStatus() == UserStatus.ACTIVE) {
                user.setLockedUntil(null);
                user.setSuspendedUntil(null);
                user.setFailedLoginCount((short) 0);
            }
        }
        if (req.getNewPassword() != null) {
            user.setPasswordHash(passwordEncoder.encode(req.getNewPassword()));
        }
        if (Boolean.TRUE.equals(req.getResetNoShowCount())) {
            user.setNoShowCount((short) 0);
        }

        var patch=Wrappers.<UserRow>lambdaUpdate().eq(UserRow::getId,userId).set(req.getRole()!=null,UserRow::getRole,user.getRole()).set(req.getStatus()!=null,UserRow::getStatus,user.getStatus())
            .set(req.getStatus()==UserStatus.ACTIVE,UserRow::getLockedUntil,null).set(req.getStatus()==UserStatus.ACTIVE,UserRow::getSuspendedUntil,null).set(req.getStatus()==UserStatus.ACTIVE,UserRow::getFailedLoginCount,(short)0)
            .set(req.getNewPassword()!=null,UserRow::getPasswordHash,user.getPasswordHash()).set(Boolean.TRUE.equals(req.getResetNoShowCount()),UserRow::getNoShowCount,(short)0);
        if(patch.getSqlSet()!=null && !patch.getSqlSet().isEmpty())userRepository.update(null,patch);
        Map<String, Object> after = Map.of(
                "role", user.getRole(), "status", user.getStatus(),
                "noShowCount", user.getNoShowCount());

        writeAuditLog(findUser(adminId), "UPDATE_USER", "user", userId.toString(),
                Map.of("before", before, "after", after));

        return toAdminUser(user);
    }

    // ── 预约管理 ───────────────────────────────────────────────────────────

    public PageResult<AdminReservationResponse> listAllReservations(
            ReservationStatus status, LocalDate dateFrom, LocalDate dateTo, int page, int pageSize) {
        return reservationReads.admin(status,dateFrom,dateTo,page,pageSize);
    }

    public java.util.List<AdminReservationResponse> listAllReservationsForExport(
            UUID userId, ReservationStatus status, LocalDate dateFrom, LocalDate dateTo) {
        return reservationReads.adminExport(userId,status,dateFrom,dateTo);
    }

    public AdminReservationResponse getAdminReservation(UUID reservationId) {
        ReservationRow r = reservationRepository.findById(reservationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("adminService.message")));
        return toAdminReservation(r);
    }

    @Transactional
    public void adminCancelReservation(UUID adminId, UUID reservationId) {
        booking.adminCancel(reservationId);

        writeAuditLog(findUser(adminId), "CANCEL_RESERVATION", "reservation",
                reservationId.toString(), Map.of("cancelledBy", "admin"));
    }

    // ── 信息修改申请 ───────────────────────────────────────────────────────

    public PageResult<AdminChangeRequestResponse> listPendingChangeRequests(int page, int pageSize) {
        return accounts.pending(page,pageSize);
    }

    @Transactional
    public AdminChangeRequestResponse handleChangeRequest(UUID requestId, UUID adminId,
                                                     HandleChangeRequestRequest req) {
        if (req.getAction() != ChangeRequestStatus.APPROVED && req.getAction() != ChangeRequestStatus.REJECTED) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("adminService.message2"));
        UserChangeRequestRow cr = changeRequestRepository.findById(requestId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("adminService.message3")));
        // Serialize decisions and other changes to the applicant in user -> request order.
        userRepository.lockById(cr.getUserId());
        cr=changeRequestRepository.lockById(requestId).orElseThrow();
        if (cr.getStatus() != ChangeRequestStatus.PENDING) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("adminService.message4"));
        }

        UserRow admin = findUser(adminId);
        cr.setStatus(req.getAction());
        cr.setHandledById(admin.getId());
        cr.setHandleNote(req.getHandleNote());
        cr.setHandledAt(timestamp());

        if (req.getAction() == ChangeRequestStatus.APPROVED) {
            applyFieldChange(userRepository.findById(cr.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), cr.getFieldName(), cr.getNewValue());
        }

        WriteSupport.update(changeRequestRepository,"request_id",cr.getId(),"status",cr.getStatus(),"handled_by",cr.getHandledById(),"handle_note",cr.getHandleNote(),"handled_at",cr.getHandledAt());
        writeAuditLog(admin, "HANDLE_CHANGE_REQUEST", "change_request", requestId.toString(),
                Map.of("field", cr.getFieldName(), "action", req.getAction(),
                        "oldValue", cr.getOldValue() != null ? cr.getOldValue() : "",
                        "newValue", cr.getNewValue()));

        return toAdminChangeRequest(cr);
    }

    private void applyFieldChange(UserRow user, String fieldName, String newValue) {
        UserService.validateFieldValue(fieldName, newValue);
        switch (fieldName) {
            case "userNo" -> {
                if (userRepository.existsByUserNo(newValue)) {
                    throw new BusinessException(ErrorCode.USER_NO_DUPLICATE);
                }
                user.setUserNo(newValue);
            }
            case "realName" -> user.setRealName(newValue);
            case "department" -> user.setDepartment(newValue);
            default -> throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, Messages.text("adminService.message5") + fieldName);
        }
        var column=switch(fieldName) {case "userNo" -> "user_no";case "realName" -> "real_name";case "department" -> "department";default -> throw new IllegalArgumentException();};
        WriteSupport.update(userRepository,"user_id",user.getId(),column,newValue);
    }

    // ── 系统规则 ───────────────────────────────────────────────────────────

    public SystemRulesResponse getSystemRules() {
        return catalog.rules(null);
    }

    @Transactional
    public SystemRulesResponse updateSystemRules(UUID adminId, UpdateSystemRulesRequest req) {
        return updateRules(adminId, null, req);
    }
    public SystemRulesResponse getLibraryRules(UUID libraryId) {
        return catalog.rules(libraryId);
    }
    @Transactional
    public void deleteLibraryRules(UUID adminId, UUID libraryId) {
        var r = systemRulesRepository.findByLibraryId(libraryId).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        systemRulesRepository.deleteById(r.getId()); writeAuditLog(findUser(adminId), "DELETE_SYSTEM_RULES", "rule", libraryId.toString(), Map.of());
    }
    @Transactional
    public SystemRulesResponse updateRules(UUID adminId, UUID libraryId, UpdateSystemRulesRequest req) {
        if (!req.getOpenTimeStart().isBefore(req.getOpenTimeEnd()) || req.getSingleMinMinutes() > req.getSingleMaxHours() * 60 || req.getSingleMaxHours() > req.getDailyMaxHours()) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("adminService.message7"));
        SystemRulesRow rules = (libraryId == null ? systemRulesRepository.findByLibraryIsNull() : systemRulesRepository.findByLibraryId(libraryId)).orElseGet(SystemRulesRow::new);
        if (libraryId != null) rules.setLibraryId(libraries.findById(libraryId).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getId());

        rules.setOpenTimeStart(req.getOpenTimeStart());
        rules.setOpenTimeEnd(req.getOpenTimeEnd());
        rules.setAdvanceDaysMax(req.getAdvanceDaysMax());
        rules.setSingleMinMinutes(req.getSingleMinMinutes());
        rules.setSingleMaxHours(req.getSingleMaxHours());
        rules.setDailyMaxHours(req.getDailyMaxHours());
        rules.setCheckinEarlyMinutes(req.getCheckinEarlyMinutes());
        rules.setCheckinLateMinutes(req.getCheckinLateMinutes());
        rules.setNoShowThreshold(req.getNoShowThreshold());
        rules.setSuspendDays(req.getSuspendDays());
        UserRow admin = findUser(adminId);
        rules.setUpdatedById(admin.getId());
        if(rules.getId()==null)systemRulesRepository.insert(rules);
        else WriteSupport.update(systemRulesRepository,"rule_id",rules.getId(),"open_time_start",rules.getOpenTimeStart(),"open_time_end",rules.getOpenTimeEnd(),"advance_days_max",rules.getAdvanceDaysMax(),"single_min_minutes",rules.getSingleMinMinutes(),"single_max_hours",rules.getSingleMaxHours(),"daily_max_hours",rules.getDailyMaxHours(),"checkin_early_minutes",rules.getCheckinEarlyMinutes(),"checkin_late_minutes",rules.getCheckinLateMinutes(),"no_show_threshold",rules.getNoShowThreshold(),"suspend_days",rules.getSuspendDays(),"updated_by",rules.getUpdatedById());

        writeAuditLog(admin, "UPDATE_SYSTEM_RULES", "rule", String.valueOf(rules.getId()),
                Map.of("openTimeStart", req.getOpenTimeStart().toString(),
                        "openTimeEnd", req.getOpenTimeEnd().toString(),
                        "advanceDaysMax", req.getAdvanceDaysMax(),
                        "singleMaxHours", req.getSingleMaxHours(),
                        "dailyMaxHours", req.getDailyMaxHours()));

        return toRulesResponse(systemRulesRepository.findById(rules.getId()).orElseThrow());
    }

    // ── 审计日志查询 ───────────────────────────────────────────────────────

    public PageResult<AuditLogResponse> listAuditLogs(
            UUID adminId, String targetType, String targetId,
            OffsetDateTime dateFrom, OffsetDateTime dateTo,
            int page, int pageSize) {
        return activity.audit(adminId,targetType,targetId,dateFrom,dateTo,page,pageSize);
    }

    // ── 私有工具 ───────────────────────────────────────────────────────────

    private UserRow findUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private void writeAuditLog(UserRow admin, String actionType, String targetType,
                               String targetId, Map<String, Object> detail) {
        AuditLogRow log = new AuditLogRow();
        var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes request) log.setIpAddress(request.getRequest().getRemoteAddr());
        log.setAdminId(admin.getId());
        log.setActionType(actionType);
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        log.setDetail(detail);
        auditLogRepository.insert(log);
    }

    static AdminUserResponse toAdminUser(UserRow u) {
        return new AdminUserResponse(
                u.getId(), u.getUserNo(), u.getRealName(), u.getEmail(),
                u.getPhone(), u.getDepartment(), u.getRole(), u.getStatus(),
                u.getFailedLoginCount(), u.getNoShowCount(),
                u.getLockedUntil(), u.getSuspendedUntil(),
                u.getLastLoginAt(), u.getCreatedAt(), u.getEmailVerifiedAt());
    }

    AdminReservationResponse toAdminReservation(ReservationRow r) {
        SeatRow seat = seatRepository.findById(r.getSeatId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        UserRow user = userRepository.findById(r.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        return new AdminReservationResponse(
                r.getId(),
                user.getId(), user.getUserNo(), user.getRealName(),
                seat.getId(), seat.getSeatNo(), libraries.findById(seat.getLibraryId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getName(),
                seat.getFloor(), r.getDate(), r.getStartTime(), r.getEndTime(),
                seat.getArea(), r.getStatus(),
                r.getCheckinAt(), r.getCancelledAt(), r.getCreatedAt(), com.libseat.common.HistoricalText.cancelReason(r.getCancelReasonType(),r.getCancelReason()), r.getCompletedAt(), r.getParentId() == null ? null : r.getParentId(), r.getCancelReasonType());
    }

    AdminChangeRequestResponse toAdminChangeRequest(UserChangeRequestRow cr) {
        UserRow user = userRepository.findById(cr.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        return new AdminChangeRequestResponse(
                cr.getId(),
                user.getId(), user.getUserNo(), user.getRealName(),
                cr.getFieldName(), cr.getOldValue(), cr.getNewValue(),
                cr.getStatus(), cr.getHandleNote(),
                cr.getCreatedAt(), cr.getHandledAt());
    }

    AuditLogResponse toAuditLogResponse(AuditLogRow l) {
        UserRow admin = userRepository.findById(l.getAdminId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        return new AuditLogResponse(
                l.getId(), admin.getId(), admin.getRealName(),
                l.getActionType(), l.getTargetType(), l.getTargetId(),
                l.getDetail(), l.getIpAddress(), l.getCreatedAt());
    }

    SystemRulesResponse toRulesResponse(SystemRulesRow r) {
        UUID libraryId = r.getLibraryId() != null ? r.getLibraryId() : null;
        String libraryName = r.getLibraryId() != null ? libraries.findById(r.getLibraryId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).getName() : null;
        return new SystemRulesResponse(
                r.getId(), libraryId, libraryName,
                r.getOpenTimeStart(), r.getOpenTimeEnd(),
                r.getAdvanceDaysMax(), r.getSingleMinMinutes(), r.getSingleMaxHours(),
                r.getDailyMaxHours(), r.getCheckinEarlyMinutes(), r.getCheckinLateMinutes(),
                r.getNoShowThreshold(), r.getSuspendDays(), r.getUpdatedAt());
    }
}
