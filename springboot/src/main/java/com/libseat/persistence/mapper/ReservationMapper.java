package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.ReservationRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
public interface ReservationMapper extends BaseMapper<ReservationRow> {
    default Optional<ReservationRow> findById(UUID id) { return Optional.ofNullable(selectById(id)); }
    default boolean existsBySeatId(UUID value) { return selectCount(Wrappers.<ReservationRow>lambdaQuery().eq(ReservationRow::getSeatId,value))>0; }
    default Optional<ReservationRow> lockById(UUID id) { return Optional.ofNullable(selectOne(Wrappers.<ReservationRow>lambdaQuery().eq(ReservationRow::getId,id).last("FOR UPDATE"))); }
    default List<ReservationRow> findByUserIdAndDate(UUID user,LocalDate date) { return selectList(Wrappers.<ReservationRow>lambdaQuery().eq(ReservationRow::getUserId,user).eq(ReservationRow::getDate,date)); }
    default List<ReservationRow> findByParentId(UUID id) { return selectList(Wrappers.<ReservationRow>lambdaQuery().eq(ReservationRow::getParentId,id)); }
    default boolean existsByParentIdAndStatusIn(UUID id,Collection<ReservationStatus> states) { return selectCount(Wrappers.<ReservationRow>lambdaQuery().eq(ReservationRow::getParentId,id).in(ReservationRow::getStatus,states))>0; }
    default List<ReservationRow> findConflicting(UUID seat,LocalDate date,LocalTime start,LocalTime end,Collection<ReservationStatus> excluded) { return selectList(Wrappers.<ReservationRow>lambdaQuery().eq(ReservationRow::getSeatId,seat).eq(ReservationRow::getDate,date).lt(ReservationRow::getStartTime,end).gt(ReservationRow::getEndTime,start).notIn(ReservationRow::getStatus,excluded)); }
    default List<UUID> expiryIds(LocalDate day) { return selectList(Wrappers.<ReservationRow>lambdaQuery().select(ReservationRow::getId).in(ReservationRow::getStatus,ReservationStatus.ACTIVE,ReservationStatus.CHECKED_IN,ReservationStatus.IN_USE).le(ReservationRow::getDate,day)).stream().map(ReservationRow::getId).toList(); }
}
