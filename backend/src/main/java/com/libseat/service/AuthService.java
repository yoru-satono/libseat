package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.WriteSupport;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

import com.libseat.common.Messages;
import java.util.UUID;

import com.libseat.dto.auth.*;
import com.libseat.entity.*;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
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
public class AuthService extends com.libseat.common.BusinessTime {

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final int LOCK_MINUTES = 30;

    private final UserMapper userRepository;
    private final EmailTokenMapper emailTokenRepository;
    private final NotificationMapper notificationRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final EmailService emailService;

    @Value("${app.email.token-expiry-hours:24}")
    private int tokenExpiryHours;

    @Transactional
    public void register(RegisterRequest req) {
        if (userRepository.existsByUserNo(req.getUserNo())) {
            throw new BusinessException(ErrorCode.USER_NO_DUPLICATE);
        }
        if (userRepository.existsByEmail(req.getEmail())) {
            throw new BusinessException(ErrorCode.EMAIL_DUPLICATE);
        }

        UserRow user = new UserRow();
        user.setUserNo(req.getUserNo());
        user.setRealName(req.getRealName());
        user.setPasswordHash(passwordEncoder.encode(req.getPassword()));
        user.setEmail(req.getEmail());
        user.setPhone(req.getPhone());
        user.setDepartment(req.getDepartment());
        user.setRole(UserRole.STUDENT);
        user.setStatus(UserStatus.INACTIVE);
        userRepository.insert(user);

        String token = generateSecureToken();
        EmailTokenRow et = new EmailTokenRow();
        et.setUserId(user.getId());
        et.setToken(token);
        et.setType(TokenType.ACTIVATION);
        et.setExpiresAt(timestamp().plusHours(tokenExpiryHours));
        emailTokenRepository.insert(et);

        emailService.sendActivation(user.getEmail(), user.getRealName(), token);
    }

    @Transactional
    public void activate(String token) {
        EmailTokenRow et = lockedEmailToken(token, TokenType.ACTIVATION);
        UserRow user = userRepository.findById(et.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (user.getStatus() == UserStatus.LOCKED
                || user.getLockedUntil() != null && user.getLockedUntil().isAfter(timestamp())) {
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED);
        }
        et.setUsedAt(timestamp());
        if (user.getStatus() == UserStatus.INACTIVE) user.setStatus(UserStatus.ACTIVE);
        if (user.getEmailVerifiedAt() == null) user.setEmailVerifiedAt(timestamp());
        WriteSupport.update(emailTokenRepository,"token_id",et.getId(),"used_at",et.getUsedAt());
        WriteSupport.update(userRepository,"user_id",user.getId(),"status",user.getStatus(),"email_verified_at",user.getEmailVerifiedAt());
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public TokenPairResponse login(LoginRequest req) {
        UserRow user = userRepository.findByUserNo(req.getUserNo())
                .orElseThrow(() -> new BusinessException(ErrorCode.WRONG_CREDENTIALS));

        if (user.getStatus() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.getStatus() == UserStatus.LOCKED) {
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED);
        }
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(timestamp())) {
            throw new BusinessException(ErrorCode.ACCOUNT_LOCKED);
        }

        if (!passwordEncoder.matches(req.getPassword(), user.getPasswordHash())) {
            short failed = (short) (user.getFailedLoginCount() + 1);
            user.setFailedLoginCount(failed);
            if (failed >= MAX_FAILED_ATTEMPTS) {
                user.setLockedUntil(timestamp().plusMinutes(LOCK_MINUTES));
                user.setFailedLoginCount((short) 0);
                NotificationRow notif = new NotificationRow();
                notif.setUserId(user.getId());
                notif.setType(NotificationType.ACCOUNT_LOCKED);
                notif.setTitle(Messages.text(Messages.language(user.getPreferredLocale()), "authService.setTitle"));
                com.libseat.common.NotificationText.prepare(notif, userRepository.findById(notif.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)), MAX_FAILED_ATTEMPTS, LOCK_MINUTES);
                notificationRepository.insert(notif);
            }
            WriteSupport.update(userRepository,"user_id",user.getId(),"failed_login_count",user.getFailedLoginCount(),"locked_until",user.getLockedUntil());
            throw new BusinessException(ErrorCode.WRONG_CREDENTIALS);
        }

        user.setFailedLoginCount((short) 0);
        user.setLockedUntil(null);
        user.setLastLoginAt(timestamp());

        WriteSupport.update(userRepository,"user_id",user.getId(),"failed_login_count",user.getFailedLoginCount(),"locked_until",user.getLockedUntil(),"last_login_at",user.getLastLoginAt());
        return buildTokenPair(user);
    }

    public TokenPairResponse refresh(RefreshTokenRequest req) {
        Claims claims;
        try {
            claims = jwtService.parse(req.getRefreshToken());
        } catch (JwtException | IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.TOKEN_INVALID);
        }
        if (!"refresh".equals(claims.get("tokenType", String.class))) {
            throw new BusinessException(ErrorCode.TOKEN_INVALID);
        }

        UUID userId = UUID.fromString(claims.getSubject());
        UserRow user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.TOKEN_INVALID));

        var error = com.libseat.common.AccountPolicy.loginError(user, timestamp());
        if (error != null) throw new BusinessException(error);
        return buildTokenPair(user);
    }

    @Transactional
    public void forgotPassword(ForgotPasswordRequest req) {
        userRepository.findByEmail(req.getEmail()).ifPresent(user -> {
            String token = generateSecureToken();
            EmailTokenRow et = new EmailTokenRow();
            et.setUserId(user.getId());
            et.setToken(token);
            et.setType(TokenType.PASSWORD_RESET);
            et.setExpiresAt(timestamp().plusHours(tokenExpiryHours));
            emailTokenRepository.insert(et);
            var locale = user.getPreferredLocale() == null ? Messages.currentLocale() : Messages.language(user.getPreferredLocale());
            Messages.withLocale(locale, () -> emailService.sendPasswordReset(user.getEmail(), user.getRealName(), token));
        });
    }

    @Transactional
    public void resetPassword(ResetPasswordRequest req) {
        EmailTokenRow et = lockedEmailToken(req.getToken(), TokenType.PASSWORD_RESET);

        et.setUsedAt(timestamp());
        WriteSupport.update(emailTokenRepository,"token_id",et.getId(),"used_at",et.getUsedAt());
        WriteSupport.update(userRepository,"user_id",et.getUserId(),"password_hash",passwordEncoder.encode(req.getNewPassword()));
    }

    @Transactional
    public void confirmEmailChange(String token) {
        EmailTokenRow et = lockedEmailToken(token, TokenType.EMAIL_CHANGE);
        UserRow user = userRepository.findById(et.getUserId()).orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (et.getTargetEmail() == null || !et.getTargetEmail().equals(user.getPendingEmail())) {
            throw new BusinessException(ErrorCode.TOKEN_INVALID);
        }

        et.setUsedAt(timestamp());
        if (userRepository.existsByEmail(et.getTargetEmail())) throw new BusinessException(ErrorCode.EMAIL_DUPLICATE);
        user.setEmail(et.getTargetEmail());
        user.setEmailVerifiedAt(timestamp());
        user.setPendingEmail(null);
        WriteSupport.update(emailTokenRepository,"token_id",et.getId(),"used_at",et.getUsedAt());
        WriteSupport.update(userRepository,"user_id",user.getId(),"email",user.getEmail(),"email_verified_at",user.getEmailVerifiedAt(),"pending_email",user.getPendingEmail());
    }

    /** All consumers lock the user first, matching profile updates and token invalidation. */
    private EmailTokenRow lockedEmailToken(String token, TokenType type) {
        EmailTokenRow et = emailTokenRepository.findByToken(token)
                .orElseThrow(() -> new BusinessException(ErrorCode.TOKEN_INVALID));
        validateEmailToken(et, type);
        userRepository.lockById(et.getUserId());
        et=emailTokenRepository.findById(et.getId()).orElseThrow();
        // Revalidate after the user lock serializes token consumption.
        validateEmailToken(et, type);
        return et;
    }

    private void validateEmailToken(EmailTokenRow et, TokenType expectedType) {
        if (et.getType() != expectedType || et.getUsedAt() != null) {
            throw new BusinessException(ErrorCode.TOKEN_INVALID);
        }
        if (et.getExpiresAt().isBefore(timestamp())) {
            throw new BusinessException(ErrorCode.TOKEN_EXPIRED);
        }
    }

    private TokenPairResponse buildTokenPair(UserRow user) {
        return new TokenPairResponse(
                jwtService.generateAccessToken(user),
                jwtService.generateRefreshToken(user.getId()),
                jwtService.getAccessExpiry());
    }

    private String generateSecureToken() {
        byte[] bytes = new byte[48];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
