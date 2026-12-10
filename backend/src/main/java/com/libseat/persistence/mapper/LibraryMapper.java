package com.libseat.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.libseat.persistence.model.LibraryRow;

import java.util.*;
import java.time.*;
import com.libseat.entity.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
public interface LibraryMapper extends BaseMapper<LibraryRow> {
    default Optional<LibraryRow> findById(UUID id) { return Optional.ofNullable(selectById(id)); }
    default boolean existsByName(String value) { return selectCount(Wrappers.<LibraryRow>lambdaQuery().eq(LibraryRow::getName,value))>0; }
}
