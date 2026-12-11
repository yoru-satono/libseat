package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.EmailTokenRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
public interface EmailTokenMapper extends BaseMapper<EmailTokenRow> {
    default Optional<EmailTokenRow> findById(UUID id) { return Optional.ofNullable(selectById(id)); }
    default Optional<EmailTokenRow> findByToken(String value) { return Optional.ofNullable(selectOne(Wrappers.<EmailTokenRow>lambdaQuery().eq(EmailTokenRow::getToken,value))); }
    default int invalidate(UUID user,TokenType type,OffsetDateTime now) { return update(null,Wrappers.<EmailTokenRow>lambdaUpdate().eq(EmailTokenRow::getUserId,user).eq(EmailTokenRow::getType,type).isNull(EmailTokenRow::getUsedAt).set(EmailTokenRow::getUsedAt,now)); }
    default int deleteExpired(OffsetDateTime now) { return delete(Wrappers.<EmailTokenRow>lambdaQuery().lt(EmailTokenRow::getExpiresAt,now).isNull(EmailTokenRow::getUsedAt)); }
}
