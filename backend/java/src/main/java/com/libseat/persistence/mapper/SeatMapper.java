package com.libseat.persistence.mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.libseat.persistence.model.SeatRow;
import com.libseat.dto.seat.SeatResponse;
import com.libseat.entity.*;
import java.time.*;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;
import java.util.*;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
public interface SeatMapper extends BaseMapper<SeatRow> {
 Page<SeatResponse> browse(Page<SeatResponse> page,@Param("library") UUID library,@Param("floor") Short floor,@Param("area") SeatArea area,@Param("computer") Boolean computer,@Param("power") Boolean power,@Param("window") Boolean window,@Param("date") LocalDate date,@Param("start") LocalTime start,@Param("end") LocalTime end,@Param("availableOnly") boolean availableOnly,@Param("status") SeatStatus status);

    default Optional<SeatRow> findById(UUID id) { return Optional.ofNullable(selectById(id)); }
    default boolean existsByLibraryId(UUID value) { return selectCount(Wrappers.<SeatRow>lambdaQuery().eq(SeatRow::getLibraryId,value))>0; }
    default boolean existsByQrToken(String value) { return selectCount(Wrappers.<SeatRow>lambdaQuery().eq(SeatRow::getQrToken,value))>0; }
    default Optional<SeatRow> lockById(UUID id) { return Optional.ofNullable(selectOne(Wrappers.<SeatRow>lambdaQuery().eq(SeatRow::getId,id).last("FOR UPDATE"))); }
    default boolean existsByLibraryIdAndSeatNo(UUID library,String number) { return selectCount(Wrappers.<SeatRow>lambdaQuery().eq(SeatRow::getLibraryId,library).eq(SeatRow::getSeatNo,number))>0; }
}
