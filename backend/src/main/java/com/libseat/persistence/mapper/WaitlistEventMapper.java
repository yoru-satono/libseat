package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.WaitlistEventRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
public interface WaitlistEventMapper extends BaseMapper<WaitlistEventRow> {
    default Optional<WaitlistEventRow> findById(UUID id) { return Optional.ofNullable(selectById(id)); }
}
