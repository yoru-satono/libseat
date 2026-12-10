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
import java.time.*;
import java.util.*;
import java.util.function.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component @RequiredArgsConstructor
public class ActivityQueries {
    private final WaitlistMapper waitlists;
    private final SeatMapper seats;
    private final LibraryMapper libraries;
    private final NotificationMapper notifications;
    private final AuditLogMapper audit;
    private final UserMapper users;
    public PageResult<WaitlistResponse> waitlists(UUID owner,WaitlistStatus status,int number,int size) {
        var page=QuerySupport.<WaitlistRow>page(number,size);waitlists.selectPage(page,Wrappers.<WaitlistRow>lambdaQuery().eq(WaitlistRow::getUserId,owner).eq(status!=null,WaitlistRow::getStatus,status).orderByDesc(WaitlistRow::getCreatedAt));
        var seatMap=QuerySupport.index(QuerySupport.batch(QuerySupport.ids(page.getRecords(),WaitlistRow::getSeatId),seats::selectByIds),SeatRow::getId);
        var libMap=QuerySupport.index(QuerySupport.batch(QuerySupport.ids(seatMap.values(),SeatRow::getLibraryId),libraries::selectByIds),LibraryRow::getId);
        return QuerySupport.result(page,page.getRecords().stream().map(w->{var s=seatMap.get(w.getSeatId());return new WaitlistResponse(w.getId(),s.getId(),s.getSeatNo(),libMap.get(s.getLibraryId()).getName(),s.getFloor(),s.getArea(),w.getDate(),w.getStartTime(),w.getEndTime(),w.getStatus(),w.getNotifiedAt(),w.getExpiresAt(),w.getCreatedAt(),w.getOfferedStartTime(),w.getOfferedEndTime());}).toList(),number,size);
    }
    public PageResult<NotificationResponse> notifications(UUID owner,Boolean read,int number,int size) {
        var page=QuerySupport.<NotificationRow>page(number,size);notifications.selectPage(page,Wrappers.<NotificationRow>lambdaQuery().eq(NotificationRow::getUserId,owner).eq(read!=null,NotificationRow::getIsRead,read).orderByDesc(NotificationRow::getCreatedAt));
        return QuerySupport.result(page,page.getRecords().stream().map(n->{var text=NotificationText.render(n.getTemplateId(),n.getTemplateArgs(),n.getTitle(),n.getContent());return new NotificationResponse(n.getId(),n.getType(),text[0],text[1],n.getRelatedId(),Boolean.TRUE.equals(n.getIsRead()),n.getReadAt(),n.getCreatedAt());}).toList(),number,size);
    }
    public long unread(UUID owner) { return notifications.selectCount(Wrappers.<NotificationRow>lambdaQuery().eq(NotificationRow::getUserId,owner).eq(NotificationRow::getIsRead,false)); }
    public PageResult<AuditLogResponse> audit(UUID admin,String type,String target,OffsetDateTime from,OffsetDateTime to,int number,int size) {
        var page=QuerySupport.<AuditLogRow>page(number,size);audit.selectPage(page,Wrappers.<AuditLogRow>lambdaQuery().eq(admin!=null,AuditLogRow::getAdminId,admin).eq(type!=null,AuditLogRow::getTargetType,type).eq(target!=null,AuditLogRow::getTargetId,target).ge(from!=null,AuditLogRow::getCreatedAt,from).le(to!=null,AuditLogRow::getCreatedAt,to).orderByDesc(AuditLogRow::getCreatedAt));
        var owners=QuerySupport.index(QuerySupport.batch(QuerySupport.ids(page.getRecords(),AuditLogRow::getAdminId),users::selectByIds),UserRow::getId);
        return QuerySupport.result(page,page.getRecords().stream().map(r->new AuditLogResponse(r.getId(),r.getAdminId(),owners.get(r.getAdminId()).getRealName(),r.getActionType(),r.getTargetType(),r.getTargetId(),r.getDetail(),r.getIpAddress(),r.getCreatedAt())).toList(),number,size);
    }
}
