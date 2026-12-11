package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import com.libseat.common.*;
import com.libseat.entity.*;
import com.libseat.exception.BusinessException;
import java.time.*;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** Executes only inside the kernel's authorized, bounded repeatable-read transaction. */
final class OnlineRecords {
    record Page(long total,List<Map<String,Object>> items,boolean complete) {}
    private static final String LOCATION=" r.date between :from::date and :to::date and (:library::uuid is null or s.library_id=:library::uuid) and (:floor::integer is null or s.floor=:floor::integer) and (:area::text is null or s.area::text=:area) ";
    private static final String FIELDS="r.seat_id as \"seatId\",s.seat_no as \"seatNo\",s.library_id as \"libraryId\",l.name as \"libraryName\",s.floor,s.area::text as area,r.date::text as date,r.start_time::text as \"startTime\",r.end_time::text as \"endTime\",r.status::text as status";
    private static final String PROCESS=process();
    private static String process(){
        try{var sql=new ClassPathResource("analytics/waitlist-process.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);return sql.substring(0,sql.indexOf("select jsonb_build_object("));}
        catch(java.io.IOException e){throw new ExceptionInInitializerError(e);}
    }
    private static void pagination(int page,int size){if(page<1 || page>1_000_000 || size<1 || size>100)throw new BusinessException(ErrorCode.PARAM_INVALID);}
    private static Map<String,Object> args(Query q,int page,int size){
        pagination(page,size);var a=new HashMap<String,Object>();a.put("from",q.dateFrom());a.put("to",q.dateTo());a.put("library",q.libraryId());a.put("floor",q.floor());a.put("area",q.area());a.put("limit",size);a.put("offset",(page-1L)*size);return a;
    }
    static Page reservations(JdbcTemplate jdbc,Query q,ReservationCohort cohort,int page,int size){
        var a=args(q,page,size);
        String condition=switch(cohort){case ALL->"true";case CHECKED->"r.status in ('CHECKED_IN','IN_USE','COMPLETED') and r.checkin_at is not null";case DETERMINED->"(r.status in ('CHECKED_IN','IN_USE','COMPLETED') and r.checkin_at is not null) or r.status='NO_SHOW'";default->"r.status='"+cohort.name()+"'";};
        String from=" from reservations r join seats s using(seat_id) join libraries l using(library_id) where r.parent_id is null and "+LOCATION+" and ("+condition+")";
        return page(jdbc,"",from,"r.reservation_id as id,"+FIELDS+",(to_jsonb(r.checkin_at)#>>'{}') as \"checkinAt\",(to_jsonb(r.completed_at)#>>'{}') as \"completedAt\"","r.date desc,r.reservation_id",a);
    }
    static Page waitlists(JdbcTemplate jdbc,Query q,Instant asOf,WaitlistCohort cohort,String state,String reason,String conversion,int page,int size){
        var a=args(q,page,size);a.put("asOf",asOf.atOffset(ZoneOffset.UTC));a.put("state",validated(state,WaitlistStatus.class));a.put("reason",validated(reason,WaitlistTerminalReason.class));a.put("source",validated(conversion,WaitlistConversionSource.class));
        String condition=switch(cohort){case ALL->"true";case COMPLETE->"p.created is not null";case INCOMPLETE->"p.created is null";case TERMINATED->"p.created is not null and p.terminal is not null";case NOTIFIED_TERMINATED->"p.created is not null and p.notified and p.terminal is not null";case NOTIFIED_CONVERTED->"p.created is not null and p.notified and p.reason='CONVERTED'";case PENDING_NOTIFIED->"p.created is not null and p.notified and p.terminal is null";case CONVERTED,EXPIRED->"r.status='"+cohort.name()+"'";case PENDING->"r.status in ('WAITING','NOTIFIED')";};
        String from=" from processes p join waitlists r using(waitlist_id) join seats s using(seat_id) join libraries l using(library_id) where ("+condition+") and (:state::text is null or r.status::text=:state) and (:reason::text is null or (p.created is not null and p.reason=:reason)) and (:source::text is null or (p.created is not null and p.source=:source))";
        return page(jdbc,PROCESS,from,"r.waitlist_id as id,"+FIELDS+",(p.created is not null) as complete,p.notified,p.reason,p.source,(to_jsonb(p.created)#>>'{}') as \"createdAt\",(to_jsonb(p.terminal)#>>'{}') as \"terminalAt\",(to_jsonb(r.notified_at)#>>'{}') as \"notifiedAt\",(to_jsonb(r.expires_at)#>>'{}') as \"expiresAt\",r.offered_start_time::text as \"offeredStartTime\",r.offered_end_time::text as \"offeredEndTime\"","r.date desc,r.waitlist_id",a);
    }
    private static <E extends Enum<E>> String validated(String value,Class<E> type){if(value==null)return null;try{return Enum.valueOf(type,value).name();}catch(IllegalArgumentException e){throw new BusinessException(ErrorCode.PARAM_INVALID);}}
    private static Page page(JdbcTemplate jdbc,String cte,String from,String fields,String order,Map<String,Object> args){
        var query=new NamedParameterJdbcTemplate(jdbc);long total=safe(query.queryForObject(cte+"select count(*)"+from,args,Long.class));
        return new Page(total,query.queryForList(cte+"select "+fields+from+" order by "+order+" limit :limit offset :offset",args),false);
    }
    static Page events(JdbcTemplate jdbc,UUID id,Instant asOf,int page,int size){
        pagination(page,size);if(jdbc.queryForObject("select count(*) from waitlists where waitlist_id=?",Long.class,id)==0)throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        var args=new HashMap<String,Object>();args.put("id",id);args.put("asOf",asOf.atOffset(ZoneOffset.UTC));args.put("limit",size);args.put("offset",(page-1L)*size);
        String from=" from waitlist_events where waitlist_id=:id and occurred_at<=:asOf::timestamptz";
        var values=page(jdbc,"",from,"event_id as id,(to_jsonb(occurred_at)#>>'{}') as \"occurredAt\",from_status as \"fromStatus\",to_status as \"toStatus\",event_type as type,terminal_reason as reason,conversion_source as source,offered_start_time::text as \"offeredStartTime\",offered_end_time::text as \"offeredEndTime\",(to_jsonb(notification_deadline)#>>'{}') as \"notificationDeadline\",reservation_id as \"reservationId\"","occurred_at,event_id",args);
        boolean complete=Boolean.TRUE.equals(new NamedParameterJdbcTemplate(jdbc).queryForObject("select exists(select 1"+from+" and event_type='CREATED')",args,Boolean.class));
        return new Page(values.total(),values.items(),complete);
    }
}
