package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.UserChangeRequestRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
public interface UserChangeRequestMapper extends BaseMapper<UserChangeRequestRow> {
    default Optional<UserChangeRequestRow> findById(UUID id) { return Optional.ofNullable(selectById(id)); }
    default Optional<UserChangeRequestRow> lockById(UUID id) { return Optional.ofNullable(selectOne(Wrappers.<UserChangeRequestRow>lambdaQuery().eq(UserChangeRequestRow::getId,id).last("FOR UPDATE"))); }
    default boolean existsByUserIdAndFieldNameAndStatus(UUID user,String field,ChangeRequestStatus state) { return selectCount(Wrappers.<UserChangeRequestRow>lambdaQuery().eq(UserChangeRequestRow::getUserId,user).eq(UserChangeRequestRow::getFieldName,field).eq(UserChangeRequestRow::getStatus,state))>0; }
}
