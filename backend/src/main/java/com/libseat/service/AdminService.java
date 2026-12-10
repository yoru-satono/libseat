package com.libseat.service;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.dto.PageResult;
import com.libseat.dto.admin.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import com.libseat.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class AdminService extends com.libseat.common.BusinessTime {
    private final com.libseat.persistence.query.CatalogQueries catalog;

    private final com.libseat.persistence.query.ReservationQueries reservationReads;

    private final com.libseat.persistence.query.ActivityQueries activity;

    private final com.libseat.persistence.query.AccountQueries accounts;


    @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager em;

    private final UserRepository userRepository;
    private final ReservationRepository reservationRepository;
    private final UserChangeRequestRepository changeRequestRepository;
    private final SystemRulesRepository systemRulesRepository;
    private final AuditLogRepository auditLogRepository;
    private final PasswordEncoder passwordEncoder;
    @org.springframework.beans.factory.annotation.Autowired private ReservationService booking;
    @org.springframework.beans.factory.annotation.Autowired private LibraryRepository libraries;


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
        User user = findUser(userId);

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
        Reservation r = reservationRepository.findById(reservationId)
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
        UserChangeRequest cr = changeRequestRepository.findById(requestId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, Messages.message("adminService.message3")));
        // Serialize decisions and other changes to the applicant in user -> request order.
        userRepository.lockById(cr.getUser().getId());
        em.refresh(cr.getUser());
        em.refresh(cr, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (cr.getStatus() != ChangeRequestStatus.PENDING) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("adminService.message4"));
        }

        User admin = findUser(adminId);
        cr.setStatus(req.getAction());
        cr.setHandledBy(admin);
        cr.setHandleNote(req.getHandleNote());
        cr.setHandledAt(timestamp());

        if (req.getAction() == ChangeRequestStatus.APPROVED) {
            applyFieldChange(cr.getUser(), cr.getFieldName(), cr.getNewValue());
        }

        writeAuditLog(admin, "HANDLE_CHANGE_REQUEST", "change_request", requestId.toString(),
                Map.of("field", cr.getFieldName(), "action", req.getAction(),
                        "oldValue", cr.getOldValue() != null ? cr.getOldValue() : "",
                        "newValue", cr.getNewValue()));

        return toAdminChangeRequest(cr);
    }

    private void applyFieldChange(User user, String fieldName, String newValue) {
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
        systemRulesRepository.delete(r); writeAuditLog(findUser(adminId), "DELETE_SYSTEM_RULES", "rule", libraryId.toString(), Map.of());
    }
    @Transactional
    public SystemRulesResponse updateRules(UUID adminId, UUID libraryId, UpdateSystemRulesRequest req) {
        if (!req.getOpenTimeStart().isBefore(req.getOpenTimeEnd()) || req.getSingleMinMinutes() > req.getSingleMaxHours() * 60 || req.getSingleMaxHours() > req.getDailyMaxHours()) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("adminService.message7"));
        SystemRules rules = (libraryId == null ? systemRulesRepository.findByLibraryIsNull() : systemRulesRepository.findByLibraryId(libraryId)).orElseGet(SystemRules::new);
        if (libraryId != null) rules.setLibrary(libraries.findById(libraryId).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)));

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
        User admin = findUser(adminId);
        rules.setUpdatedBy(admin);
        systemRulesRepository.save(rules);

        writeAuditLog(admin, "UPDATE_SYSTEM_RULES", "rule", String.valueOf(rules.getId()),
                Map.of("openTimeStart", req.getOpenTimeStart().toString(),
                        "openTimeEnd", req.getOpenTimeEnd().toString(),
                        "advanceDaysMax", req.getAdvanceDaysMax(),
                        "singleMaxHours", req.getSingleMaxHours(),
                        "dailyMaxHours", req.getDailyMaxHours()));

        return toRulesResponse(rules);
    }

    // ── 审计日志查询 ───────────────────────────────────────────────────────

    public PageResult<AuditLogResponse> listAuditLogs(
            UUID adminId, String targetType, String targetId,
            OffsetDateTime dateFrom, OffsetDateTime dateTo,
            int page, int pageSize) {
        return activity.audit(adminId,targetType,targetId,dateFrom,dateTo,page,pageSize);
    }

    // ── 私有工具 ───────────────────────────────────────────────────────────

    private User findUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    private void writeAuditLog(User admin, String actionType, String targetType,
                               String targetId, Map<String, Object> detail) {
        AuditLog log = new AuditLog();
        var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes request) log.setIpAddress(request.getRequest().getRemoteAddr());
        log.setAdmin(admin);
        log.setActionType(actionType);
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        log.setDetail(detail);
        auditLogRepository.save(log);
    }

    static AdminUserResponse toAdminUser(User u) {
        return new AdminUserResponse(
                u.getId(), u.getUserNo(), u.getRealName(), u.getEmail(),
                u.getPhone(), u.getDepartment(), u.getRole(), u.getStatus(),
                u.getFailedLoginCount(), u.getNoShowCount(),
                u.getLockedUntil(), u.getSuspendedUntil(),
                u.getLastLoginAt(), u.getCreatedAt(), u.getEmailVerifiedAt());
    }

    static AdminReservationResponse toAdminReservation(Reservation r) {
        Seat seat = r.getSeat();
        User user = r.getUser();
        return new AdminReservationResponse(
                r.getId(),
                user.getId(), user.getUserNo(), user.getRealName(),
                seat.getId(), seat.getSeatNo(), seat.getLibrary().getName(),
                seat.getFloor(), r.getDate(), r.getStartTime(), r.getEndTime(),
                seat.getArea(), r.getStatus(),
                r.getCheckinAt(), r.getCancelledAt(), r.getCreatedAt(), r.localizedCancelReason(), r.getCompletedAt(), r.getParent() == null ? null : r.getParent().getId(), r.getCancelReasonType());
    }

    static AdminChangeRequestResponse toAdminChangeRequest(UserChangeRequest cr) {
        User user = cr.getUser();
        return new AdminChangeRequestResponse(
                cr.getId(),
                user.getId(), user.getUserNo(), user.getRealName(),
                cr.getFieldName(), cr.getOldValue(), cr.getNewValue(),
                cr.getStatus(), cr.getHandleNote(),
                cr.getCreatedAt(), cr.getHandledAt());
    }

    static AuditLogResponse toAuditLogResponse(AuditLog l) {
        User admin = l.getAdmin();
        return new AuditLogResponse(
                l.getId(), admin.getId(), admin.getRealName(),
                l.getActionType(), l.getTargetType(), l.getTargetId(),
                l.getDetail(), l.getIpAddress(), l.getCreatedAt());
    }

    static SystemRulesResponse toRulesResponse(SystemRules r) {
        UUID libraryId = r.getLibrary() != null ? r.getLibrary().getId() : null;
        String libraryName = r.getLibrary() != null ? r.getLibrary().getName() : null;
        return new SystemRulesResponse(
                r.getId(), libraryId, libraryName,
                r.getOpenTimeStart(), r.getOpenTimeEnd(),
                r.getAdvanceDaysMax(), r.getSingleMinMinutes(), r.getSingleMaxHours(),
                r.getDailyMaxHours(), r.getCheckinEarlyMinutes(), r.getCheckinLateMinutes(),
                r.getNoShowThreshold(), r.getSuspendDays(), r.getUpdatedAt());
    }
}
