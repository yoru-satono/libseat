package com.libseat.service;
import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.WriteSupport;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;

import com.libseat.dto.PageResult;
import com.libseat.dto.notification.NotificationResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class NotificationService extends com.libseat.common.BusinessTime {
    private final com.libseat.persistence.query.ActivityQueries reads;


    private final NotificationMapper notificationRepository;

    public PageResult<NotificationResponse> listNotifications(
            UUID userId, Boolean isRead, int page, int pageSize) {
        return reads.notifications(userId,isRead,page,pageSize);
    }

    public long countUnread(UUID userId) {
        return reads.unread(userId);
    }

    @Transactional
    public void markRead(UUID userId, UUID notificationId) {
        NotificationRow n = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!n.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        if (!Boolean.TRUE.equals(n.getIsRead())) {
            n.setIsRead(true);
            n.setReadAt(timestamp());
            WriteSupport.update(notificationRepository,"notification_id",n.getId(),"is_read",n.getIsRead(),"read_at",n.getReadAt());
        }
    }

    @Transactional
    public void markAllRead(UUID userId) {
        notificationRepository.markAllRead(userId, timestamp());
    }

    @Transactional
    public void deleteNotification(UUID userId, UUID notificationId) {
        NotificationRow n = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        if (!n.getUserId().equals(userId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        notificationRepository.deleteById(n.getId());
    }

    private static NotificationResponse toResponse(NotificationRow n) {
        var text = com.libseat.common.NotificationText.render(n.getTemplateId(),n.getTemplateArgs(),n.getTitle(),n.getContent());
        return new NotificationResponse(
                n.getId(), n.getType(), text[0], text[1],
                n.getRelatedId(), Boolean.TRUE.equals(n.getIsRead()), n.getReadAt(), n.getCreatedAt());
    }
}
