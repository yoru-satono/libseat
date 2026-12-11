package com.libseat.persistence.query;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.libseat.persistence.mapper.*;
import com.libseat.persistence.model.*;
import com.libseat.common.*;
import com.libseat.entity.*;
import com.libseat.dto.*;
import com.libseat.dto.admin.*;
import com.libseat.dto.reservation.*;
import com.libseat.dto.seat.*;
import com.libseat.dto.library.*;
import com.libseat.dto.user.*;
import com.libseat.dto.waitlist.*;
import com.libseat.dto.notification.*;
import com.libseat.exception.BusinessException;
import java.time.*;
import java.util.*;
import java.util.function.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component @RequiredArgsConstructor
public class CatalogQueries {
    private final SeatMapper seats;
    private final LibraryMapper libraries;
    private final SystemRulesMapper rules;
    public List<LibraryResponse> libraries() { return libraries.selectList(Wrappers.emptyWrapper()).stream().map(l->new LibraryResponse(l.getId(),l.getName(),l.getAddress(),l.getLogoUrl(),l.getCreatedAt())).toList(); }
    public SystemRulesResponse rules(UUID library) {
        if(library!=null && libraries.selectById(library)==null) throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        var r=library==null?null:rules.selectOne(Wrappers.<SystemRulesRow>lambdaQuery().eq(SystemRulesRow::getLibraryId,library));
        if(r==null)r=rules.selectOne(Wrappers.<SystemRulesRow>lambdaQuery().isNull(SystemRulesRow::getLibraryId));
        if(r==null)throw new BusinessException(library==null?ErrorCode.RESOURCE_NOT_FOUND:ErrorCode.INTERNAL_ERROR,Messages.message(library==null?"adminService.message6":"reservationService.message7"));
        var l=r.getLibraryId()==null?null:libraries.selectById(r.getLibraryId());
        return new SystemRulesResponse(r.getId(),r.getLibraryId(),l==null?null:l.getName(),r.getOpenTimeStart(),r.getOpenTimeEnd(),r.getAdvanceDaysMax(),r.getSingleMinMinutes(),r.getSingleMaxHours(),r.getDailyMaxHours(),r.getCheckinEarlyMinutes(),r.getCheckinLateMinutes(),r.getNoShowThreshold(),r.getSuspendDays(),r.getUpdatedAt());
    }
    public PageResult<SeatResponse> seats(UUID library,Short floor,SeatArea area,Boolean computer,Boolean power,Boolean window,LocalDate date,LocalTime start,LocalTime end,boolean availableOnly,boolean admin,SeatStatus status,int number,int size) {
        int count=(date==null?0:1)+(start==null?0:1)+(end==null?0:1);
        if(count!=0 && count!=3 || start!=null && !start.isBefore(end))throw new BusinessException(ErrorCode.PARAM_INVALID,Messages.message("seatService.message"));
        var page=QuerySupport.<SeatResponse>page(number,size);
        // Preserve parameter mappings in the availability projection when deriving COUNT.
        page.setOptimizeCountSql(false);
        seats.browse(page,library,floor,area,computer,power,window,date,start,end,availableOnly,admin?status:SeatStatus.AVAILABLE);
        return QuerySupport.result(page,page.getRecords(),number,size);
    }
}
