package com.libseat.persistence.mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.libseat.persistence.model.SeatRow;
import com.libseat.dto.seat.SeatResponse;
import com.libseat.entity.*;
import java.time.*;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;
public interface SeatMapper extends BaseMapper<SeatRow> {
 Page<SeatResponse> browse(Page<SeatResponse> page,@Param("library") UUID library,@Param("floor") Short floor,@Param("area") SeatArea area,@Param("computer") Boolean computer,@Param("power") Boolean power,@Param("window") Boolean window,@Param("date") LocalDate date,@Param("start") LocalTime start,@Param("end") LocalTime end,@Param("availableOnly") boolean availableOnly,@Param("status") SeatStatus status);
}
