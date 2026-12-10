package com.libseat.repository;


import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.entity.NotificationType;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationRepositoryTest extends RepositoryTestBase {
    @Autowired FixtureRows fixtures;

    @Autowired NotificationMapper notificationRepository;
    @Autowired UserMapper         userRepository;

    private UserRow user;

    @BeforeEach
    void setUp() {
        user = fixtures.insert(user());

        // 2 条未读，1 条已读
        fixtures.insert(notification(user, NotificationType.RESERVATION_SUCCESS, false));
        fixtures.insert(notification(user, NotificationType.CHECKIN_REMINDER, false));
        fixtures.insert(notification(user, NotificationType.NO_SHOW_WARNING, true));
    }

    @Test
    void countByUserIdAndIsRead_unread_returnsCorrectCount() {
        assertThat(notificationRepository.selectCount(com.baomidou.mybatisplus.core.toolkit.Wrappers.<NotificationRow>lambdaQuery().eq(NotificationRow::getUserId,user.getId()).eq(NotificationRow::getIsRead,false))).isEqualTo(2);
    }

    @Test
    void countByUserIdAndIsRead_read_returnsCorrectCount() {
        assertThat(notificationRepository.selectCount(com.baomidou.mybatisplus.core.toolkit.Wrappers.<NotificationRow>lambdaQuery().eq(NotificationRow::getUserId,user.getId()).eq(NotificationRow::getIsRead,true))).isEqualTo(1);
    }

    @Test
    void markAllRead_setsAllUnreadToRead() {
        int updated = notificationRepository.markAllRead(user.getId(), OffsetDateTime.now());
        assertThat(updated).isEqualTo(2);

        assertThat(notificationRepository.selectCount(com.baomidou.mybatisplus.core.toolkit.Wrappers.<NotificationRow>lambdaQuery().eq(NotificationRow::getUserId,user.getId()).eq(NotificationRow::getIsRead,false))).isZero();
        assertThat(notificationRepository.selectCount(com.baomidou.mybatisplus.core.toolkit.Wrappers.<NotificationRow>lambdaQuery().eq(NotificationRow::getUserId,user.getId()).eq(NotificationRow::getIsRead,true))).isEqualTo(3);
    }

    @Test
    void findByUserIdOrderByCreatedAtDesc_returnsAllNotifications() {
        assertThat(notificationRepository
                .selectPage(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<NotificationRow>(1,10),com.baomidou.mybatisplus.core.toolkit.Wrappers.<NotificationRow>lambdaQuery().eq(NotificationRow::getUserId,user.getId()).orderByDesc(NotificationRow::getCreatedAt))
                .getTotal()).isEqualTo(3);
    }

    // ---- helpers ----

    private UserRow user() {
        UserRow u = new UserRow();
        u.setUserNo("U" + System.nanoTime());
        u.setRealName("通知测试用户");
        u.setPasswordHash("hash");
        u.setEmail(System.nanoTime() + "@test.com");
        return u;
    }

    private NotificationRow notification(UserRow u, NotificationType type, boolean read) {
        NotificationRow n = new NotificationRow();
        n.setUserId(u.getId());
        n.setType(type);
        n.setTitle("测试通知");
        n.setContent("测试内容");
        n.setIsRead(read);
        return n;
    }
}
