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
public class ReservationQueries {
    private final ReservationMapper reservations;
    private final SeatMapper seats;
    private final LibraryMapper libraries;
    private final UserMapper users;
    private final SystemRulesMapper rules;
    private final Clock clock;
    private com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ReservationRow> query(UUID owner,ReservationStatus status,LocalDate from,LocalDate to) {
        return Wrappers.<ReservationRow>lambdaQuery().eq(owner!=null,ReservationRow::getUserId,owner).eq(status!=null,ReservationRow::getStatus,status).ge(from!=null,ReservationRow::getDate,from).le(to!=null,ReservationRow::getDate,to).orderByDesc(ReservationRow::getCreatedAt);
    }
    public ReservationResponse view(ReservationRow row) { return load(List.of(row),true).personal(row); }
    public PageResult<ReservationResponse> personal(UUID owner,ReservationStatus status,LocalDate from,LocalDate to,int number,int size) {
        var page=QuerySupport.<ReservationRow>page(number,size);reservations.selectPage(page,query(owner,status,from,to));var context=load(page.getRecords(),true);
        return QuerySupport.result(page,page.getRecords().stream().map(context::personal).toList(),number,size);
    }
    public PageResult<AdminReservationResponse> admin(ReservationStatus status,LocalDate from,LocalDate to,int number,int size) {
        var page=QuerySupport.<ReservationRow>page(number,size);reservations.selectPage(page,query(null,status,from,to));var context=load(page.getRecords(),false);
        return QuerySupport.result(page,page.getRecords().stream().map(context::admin).toList(),number,size);
    }
    private List<ReservationRow> export(UUID owner,ReservationStatus status,LocalDate from,LocalDate to) {
        var rows=reservations.selectList(query(owner,status,from,to).last("LIMIT 5001"));
        if(rows.size()>5000)throw new BusinessException(ErrorCode.EXPORT_LIMIT_EXCEEDED);return rows;
    }
    public List<ReservationResponse> personalExport(UUID owner,ReservationStatus status,LocalDate from,LocalDate to) {var rows=export(owner,status,from,to);var c=load(rows,true);return rows.stream().map(c::personal).toList();}
    public List<AdminReservationResponse> adminExport(UUID owner,ReservationStatus status,LocalDate from,LocalDate to) {var rows=export(owner,status,from,to);var c=load(rows,false);return rows.stream().map(c::admin).toList();}
    private Context load(List<ReservationRow> rows,boolean actions) {
        var seatMap=QuerySupport.index(QuerySupport.batch(QuerySupport.ids(rows,ReservationRow::getSeatId),seats::selectByIds),SeatRow::getId);
        var libs=QuerySupport.index(QuerySupport.batch(QuerySupport.ids(seatMap.values(),SeatRow::getLibraryId),libraries::selectByIds),LibraryRow::getId);
        var owners=QuerySupport.index(QuerySupport.batch(QuerySupport.ids(rows,ReservationRow::getUserId),users::selectByIds),UserRow::getId);
        Map<UUID,SystemRulesRow> policy=new HashMap<>();Map<UUID,List<ReservationRow>> children=new HashMap<>();
        if(actions && !rows.isEmpty()) {
            var libIds=QuerySupport.ids(seatMap.values(),SeatRow::getLibraryId);
            for(var r:rules.selectList(Wrappers.<SystemRulesRow>lambdaQuery().in(SystemRulesRow::getLibraryId,libIds).or().isNull(SystemRulesRow::getLibraryId))) {
                if(policy.put(r.getLibraryId(),r)!=null)throw new BusinessException(ErrorCode.INTERNAL_ERROR);
            }
            for(var child:reservations.selectList(Wrappers.<ReservationRow>lambdaQuery().in(ReservationRow::getParentId,QuerySupport.ids(rows,ReservationRow::getId))))children.computeIfAbsent(child.getParentId(),k->new ArrayList<>()).add(child);
        }
        return new Context(seatMap,libs,owners,policy,children,OffsetDateTime.now(clock));
    }
    private record Context(Map<UUID,SeatRow> seats,Map<UUID,LibraryRow> libraries,Map<UUID,UserRow> users,Map<UUID,SystemRulesRow> rules,Map<UUID,List<ReservationRow>> children,OffsetDateTime at) {
        String reason(ReservationRow r) {return HistoricalText.cancelReason(r.getCancelReasonType(),r.getCancelReason());}
        AdminReservationResponse admin(ReservationRow r) {var s=seats.get(r.getSeatId());var u=users.get(r.getUserId());return new AdminReservationResponse(r.getId(),u.getId(),u.getUserNo(),u.getRealName(),s.getId(),s.getSeatNo(),libraries.get(s.getLibraryId()).getName(),s.getFloor(),r.getDate(),r.getStartTime(),r.getEndTime(),s.getArea(),r.getStatus(),r.getCheckinAt(),r.getCancelledAt(),r.getCreatedAt(),reason(r),r.getCompletedAt(),r.getParentId(),r.getCancelReasonType());}
        ReservationResponse personal(ReservationRow r) {
            var s=seats.get(r.getSeatId());var u=users.get(r.getUserId());var rule=rules.getOrDefault(s.getLibraryId(),rules.get(null));
            if(rule==null)throw new BusinessException(ErrorCode.INTERNAL_ERROR,Messages.message("reservationService.message7"));
            var start=LocalDateTime.of(r.getDate(),r.getStartTime());var end=LocalDateTime.of(r.getDate(),r.getEndTime());var now=at.toLocalDateTime();var child=children.getOrDefault(r.getId(),List.of());
            boolean occupied=child.stream().anyMatch(c->ReservationCapabilities.occupying(c.getStatus()));
            boolean active=child.stream().anyMatch(c->ReservationCapabilities.occupying(c.getStatus()) && !now.isBefore(LocalDateTime.of(c.getDate(),c.getStartTime())));
            return new ReservationResponse(r.getId(),s.getId(),s.getSeatNo(),libraries.get(s.getLibraryId()).getName(),s.getFloor(),s.getArea(),r.getDate(),r.getStartTime(),r.getEndTime(),r.getStatus(),r.getCheckinAt(),r.getCancelledAt(),reason(r),r.getCreatedAt(),r.getCompletedAt(),r.getParentId(),
                ReservationCapabilities.cancel(r.getStatus(),start,now),ReservationCapabilities.checkin(r.getStatus(),start,end,rule.getCheckinEarlyMinutes(),rule.getCheckinLateMinutes(),now),
                ReservationCapabilities.renew(r.getStatus(),s.getStatus(),AccountPolicy.canReserve(u.getStatus(),u.getLockedUntil(),u.getSuspendedUntil(),at),end,occupied,now),ReservationCapabilities.checkout(r.getStatus(),r.getParentId()!=null,start,active,now),r.getCancelReasonType());
        }
    }
}
