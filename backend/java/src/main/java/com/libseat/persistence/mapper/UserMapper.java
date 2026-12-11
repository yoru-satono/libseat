package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.UserRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
public interface UserMapper extends BaseMapper<UserRow> {
    default Optional<UserRow> findById(UUID id) { return Optional.ofNullable(selectById(id)); }
    default boolean existsByUserNo(String value) { return selectCount(Wrappers.<UserRow>lambdaQuery().eq(UserRow::getUserNo,value))>0; }
    default boolean existsByEmail(String value) { return selectCount(Wrappers.<UserRow>lambdaQuery().eq(UserRow::getEmail,value))>0; }
    default Optional<UserRow> findByEmail(String value) { return Optional.ofNullable(selectOne(Wrappers.<UserRow>lambdaQuery().eq(UserRow::getEmail,value))); }
    default Optional<UserRow> findByUserNo(String value) { return Optional.ofNullable(selectOne(Wrappers.<UserRow>lambdaQuery().eq(UserRow::getUserNo,value).last("FOR UPDATE"))); }
    default Optional<UserRow> lockById(UUID id) { return Optional.ofNullable(selectOne(Wrappers.<UserRow>lambdaQuery().eq(UserRow::getId,id).last("FOR UPDATE"))); }
}
