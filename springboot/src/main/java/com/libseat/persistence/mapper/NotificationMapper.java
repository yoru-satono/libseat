package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.NotificationRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
public interface NotificationMapper extends BaseMapper<NotificationRow> {
    default Optional<NotificationRow> findById(UUID id) { return Optional.ofNullable(selectById(id)); }
    default int markAllRead(UUID user,OffsetDateTime now) { return update(null,Wrappers.<NotificationRow>lambdaUpdate().eq(NotificationRow::getUserId,user).eq(NotificationRow::getIsRead,false).set(NotificationRow::getIsRead,true).set(NotificationRow::getReadAt,now)); }
}
