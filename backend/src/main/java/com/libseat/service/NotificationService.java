package com.libseat.service;

import com.libseat.common.ErrorCode;
import com.libseat.dto.PageResult;
import com.libseat.dto.notification.NotificationResponse;
import com.libseat.entity.Notification;
import com.libseat.exception.BusinessException;
import com.libseat.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class NotificationService extends com.libseat.common.BusinessTime {
    private final com.libseat.persistence.query.ActivityQueries reads;


    private final NotificationRepository notificationRepository;

    public PageResult<NotificationResponse> listNotifications(
            UUID userId, Boolean isRead, int page, int pageSize) {
        return reads.notifications(userId,isRead,page,pageSize);
    }

    public long countUnread(UUID userId) {
        return reads.unread(userId);
    }

    @Transactional
    public void markRead(UUID userId, UUID notificationId) {
        Notification n = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!n.getUser().getId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (!Boolean.TRUE.equals(n.getIsRead())) {
            n.setIsRead(true);
            n.setReadAt(timestamp());
        }
    }

    @Transactional
    public void markAllRead(UUID userId) {
        notificationRepository.markAllRead(userId, timestamp());
    }

    @Transactional
    public void deleteNotification(UUID userId, UUID notificationId) {
        Notification n = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!n.getUser().getId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        notificationRepository.delete(n);
    }

    private static NotificationResponse toResponse(Notification n) {
        var text = com.libseat.common.NotificationText.render(n);
        return new NotificationResponse(
                n.getId(), n.getType(), text[0], text[1],
                n.getRelatedId(), Boolean.TRUE.equals(n.getIsRead()), n.getReadAt(), n.getCreatedAt());
    }
}
