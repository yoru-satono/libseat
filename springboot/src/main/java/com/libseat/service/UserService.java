package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

import com.libseat.common.Messages;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.UUID;

import com.libseat.dto.PageResult;
import com.libseat.dto.user.*;
import com.libseat.entity.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.Base64;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class UserService extends com.libseat.common.BusinessTime {
    private final com.libseat.persistence.query.AccountQueries reads;


    private final UserMapper userRepository;
    private final UserChangeRequestMapper changeRequestRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailTokenMapper emailTokenRepository;
    private final EmailService emailService;

    @Value("${app.email.token-expiry-hours:24}")
    private int tokenExpiryHours;

    public UserProfileResponse getProfile(UUID userId) {
        return toProfile(findUser(userId));
    }

    @Transactional
    public UserProfileResponse updateProfile(UUID userId, UpdateProfileRequest req) {
        userRepository.lockById(userId);
        UserRow user = findUser(userId);

        if (req.getPreferredLocale() != null) user.setPreferredLocale(req.getPreferredLocale());

        if (req.getEmail() != null && !req.getEmail().equals(user.getEmail())) {
            if (userRepository.existsByEmail(req.getEmail())) {
                throw new BusinessException(ErrorCode.EMAIL_DUPLICATE);
            }
            emailTokenRepository.invalidate(userId, TokenType.EMAIL_CHANGE, timestamp());
            user.setPendingEmail(req.getEmail());

            String token = generateSecureToken();
            EmailTokenRow et = new EmailTokenRow();
            et.setUserId(user.getId());
            et.setToken(token);
            et.setType(TokenType.EMAIL_CHANGE);
            et.setTargetEmail(req.getEmail());
            et.setExpiresAt(timestamp().plusHours(tokenExpiryHours));
            emailTokenRepository.insert(et);
            var locale = user.getPreferredLocale() == null ? Messages.currentLocale() : Messages.language(user.getPreferredLocale());
            Messages.withLocale(locale, () -> emailService.sendEmailChange(req.getEmail(), user.getRealName(), token));
        }
        if (req.getPhone() != null) {
            user.setPhone(req.getPhone());
        }
        if (req.getNewPassword() != null) {
            if (req.getOldPassword() == null
                    || !passwordEncoder.matches(req.getOldPassword(), user.getPasswordHash())) {
                throw new BusinessException(ErrorCode.WRONG_CREDENTIALS);
            }
            user.setPasswordHash(passwordEncoder.encode(req.getNewPassword()));
        }

        var patch=Wrappers.<UserRow>lambdaUpdate().eq(UserRow::getId,userId)
            .set(req.getPreferredLocale()!=null,UserRow::getPreferredLocale,user.getPreferredLocale())
            .set(req.getEmail()!=null && !req.getEmail().equals(user.getEmail()),UserRow::getPendingEmail,user.getPendingEmail())
            .set(req.getPhone()!=null,UserRow::getPhone,user.getPhone())
            .set(req.getNewPassword()!=null,UserRow::getPasswordHash,user.getPasswordHash());
        if(req.getPreferredLocale()!=null || req.getEmail()!=null && !req.getEmail().equals(user.getEmail()) || req.getPhone()!=null || req.getNewPassword()!=null)userRepository.update(null,patch);
        return toProfile(user);
    }

    @Transactional
    public ChangeRequestResponse createChangeRequest(UUID userId, ChangeFieldRequest req) {
        // Share the reviewer lock order, and reload any entity already read by JWT authentication.
        UserRow user = userRepository.lockById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));

        String fieldName = req.getFieldName();
        if (!fieldName.equals("userNo") && !fieldName.equals("realName") && !fieldName.equals("department")) {
            throw new BusinessException(ErrorCode.PARAM_FORMAT_ERROR, Messages.text("userService.message") + fieldName);
        }
        if (changeRequestRepository.existsByUserIdAndFieldNameAndStatus(
                userId, fieldName, ChangeRequestStatus.PENDING)) {
            throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("changeRequest.pending"), "CHANGE_REQUEST_ALREADY_PENDING", null);
        }

        validateFieldValue(fieldName, req.getNewValue());
        String oldValue = switch (fieldName) {
            case "userNo" -> user.getUserNo();
            case "realName" -> user.getRealName();
            case "department" -> user.getDepartment();
            default -> null;
        };

        UserChangeRequestRow cr = new UserChangeRequestRow();
        cr.setUserId(user.getId());
        cr.setFieldName(fieldName);
        cr.setOldValue(oldValue);
        cr.setNewValue(req.getNewValue());
        cr.setStatus(ChangeRequestStatus.PENDING);
        changeRequestRepository.insert(cr);

        return toChangeRequest(changeRequestRepository.findById(cr.getId()).orElseThrow());
    }

    public PageResult<ChangeRequestResponse> listMyChangeRequests(UUID userId, int page, int pageSize) {
        return reads.requests(userId,page,pageSize);
    }

    static void validateFieldValue(String field, String value) {
        int max = switch (field) { case "userNo" -> 20; case "realName" -> 50; case "department" -> 100; default -> 0; };
        if (value == null || value.isBlank() || value.length() > max) throw new BusinessException(ErrorCode.PARAM_INVALID, Messages.message("userService.message2"));
    }

    private String generateSecureToken() {
        byte[] bytes = new byte[48];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    UserRow findUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    static UserProfileResponse toProfile(UserRow u) {
        return new UserProfileResponse(
                u.getId(), u.getUserNo(), u.getRealName(), u.getEmail(),
                u.getPhone(), u.getDepartment(), u.getRole(), u.getStatus(),
                u.getNoShowCount(), u.getLastLoginAt(), u.getCreatedAt(), u.getPreferredLocale());
    }

    static ChangeRequestResponse toChangeRequest(UserChangeRequestRow cr) {
        return new ChangeRequestResponse(
                cr.getId(), cr.getFieldName(), cr.getOldValue(), cr.getNewValue(),
                cr.getStatus(), cr.getHandleNote(), cr.getCreatedAt(), cr.getHandledAt());
    }
}
