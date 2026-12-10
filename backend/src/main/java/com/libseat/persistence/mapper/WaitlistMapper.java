package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.WaitlistRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
public interface WaitlistMapper extends BaseMapper<WaitlistRow> {
    default Optional<WaitlistRow> findById(UUID id) { return Optional.ofNullable(selectById(id)); }
    default boolean existsBySeatId(UUID value) { return selectCount(Wrappers.<WaitlistRow>lambdaQuery().eq(WaitlistRow::getSeatId,value))>0; }
    default Optional<WaitlistRow> lockById(UUID id) { return Optional.ofNullable(selectOne(Wrappers.<WaitlistRow>lambdaQuery().eq(WaitlistRow::getId,id).last("FOR UPDATE"))); }
    default List<WaitlistRow> findWaitingQueue(UUID seat,LocalDate date,LocalTime start,LocalTime end) { return selectList(Wrappers.<WaitlistRow>lambdaQuery().eq(WaitlistRow::getSeatId,seat).eq(WaitlistRow::getDate,date).lt(WaitlistRow::getStartTime,end).gt(WaitlistRow::getEndTime,start).eq(WaitlistRow::getStatus,WaitlistStatus.WAITING).orderByAsc(WaitlistRow::getCreatedAt,WaitlistRow::getId)); }
    default List<WaitlistRow> findBySeatIdAndDateAndStatusIn(UUID seat,LocalDate date,Collection<WaitlistStatus> states) { return selectList(Wrappers.<WaitlistRow>lambdaQuery().eq(WaitlistRow::getSeatId,seat).eq(WaitlistRow::getDate,date).in(WaitlistRow::getStatus,states)); }
    default boolean existsByUserIdAndSeatIdAndDateAndStartTimeAndEndTimeAndStatusIn(UUID user,UUID seat,LocalDate date,LocalTime start,LocalTime end,Collection<WaitlistStatus> states) { return selectCount(Wrappers.<WaitlistRow>lambdaQuery().eq(WaitlistRow::getUserId,user).eq(WaitlistRow::getSeatId,seat).eq(WaitlistRow::getDate,date).eq(WaitlistRow::getStartTime,start).eq(WaitlistRow::getEndTime,end).in(WaitlistRow::getStatus,states))>0; }
    default List<UUID> expiryIds(OffsetDateTime now) { return selectList(Wrappers.<WaitlistRow>lambdaQuery().select(WaitlistRow::getId).in(WaitlistRow::getStatus,WaitlistStatus.WAITING,WaitlistStatus.NOTIFIED).le(WaitlistRow::getExpiresAt,now)).stream().map(WaitlistRow::getId).toList(); }
}
