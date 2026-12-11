package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.SystemRulesRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
public interface SystemRulesMapper extends BaseMapper<SystemRulesRow> {
    default Optional<SystemRulesRow> findById(Long id) { return Optional.ofNullable(selectById(id)); }
    default Optional<SystemRulesRow> findByLibraryId(UUID value) { return Optional.ofNullable(selectOne(Wrappers.<SystemRulesRow>lambdaQuery().eq(SystemRulesRow::getLibraryId,value))); }
    default Optional<SystemRulesRow> findByLibraryIsNull() { return Optional.ofNullable(selectOne(Wrappers.<SystemRulesRow>lambdaQuery().isNull(SystemRulesRow::getLibraryId))); }
}
