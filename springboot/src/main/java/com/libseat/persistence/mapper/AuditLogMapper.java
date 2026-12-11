package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.AuditLogRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
public interface AuditLogMapper extends BaseMapper<AuditLogRow> {
    default Optional<AuditLogRow> findById(Long id) { return Optional.ofNullable(selectById(id)); }
}
