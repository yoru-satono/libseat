package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import static org.assertj.core.api.Assertions.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import com.libseat.exception.BusinessException;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OnlineExplorationIntegrationTest {
    OnlineFixture f;UUID root,seat;
    final LocalDate day=LocalDate.of(2026,11,19);
    @BeforeAll void start(){f=new OnlineFixture();}
    @AfterAll void close(){f.close();}
    @BeforeEach void seed()throws Exception{
        f.load(f.document("cases.json").path("cases").get(0));
        root=f.writer.queryForObject("select reservation_id from reservations limit 1",UUID.class);
        seat=f.writer.queryForObject("select seat_id from reservations limit 1",UUID.class);
    }
    OnlineAnalyticsService service(){return f.service(Instant.parse("2026-12-08T02:00:00Z"));}
    Query q(Granularity grain){return new Query(day,LocalDate.of(2026,12,1),null,null,null,grain);}
    void cloneRoot(int days,String status){
        f.writer.update("insert into reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at) select ?,user_id,seat_id,date+?,start_time,end_time,?::reservation_status,checkin_at+(? * interval '1 day'),completed_at+(? * interval '1 day') from reservations where reservation_id=?",UUID.randomUUID(),days,status,days,days,root);
    }
    @Test void weeklyAndMonthlyUsersAreRecomputedAtCalendarBoundaries(){
        cloneRoot(1,"COMPLETED");cloneRoot(4,"COMPLETED");cloneRoot(12,"COMPLETED");
        var weekly=service().dashboard(f.owner,q(Granularity.WEEK),false).period();
        assertThat(weekly.buckets()).hasSize(3);
        assertThat(weekly.buckets()).extracting(Bucket::dateFrom).containsExactly(day,LocalDate.of(2026,11,23),LocalDate.of(2026,11,30));
        assertThat(weekly.buckets().getFirst().dateTo()).isEqualTo(LocalDate.of(2026,11,22));
        assertThat(weekly.buckets()).allSatisfy(b->assertThat(b.metrics().checkedInUserCount()).isEqualTo(1));
        assertThat(weekly.buckets().getFirst().metrics().usageMinutesPerCheckedInUser()).isEqualByComparingTo("120");
        assertThat(weekly.summary().checkedInUserCount()).isEqualTo(1);
        assertThat(weekly.summary().usageMinutesPerCheckedInUser()).isEqualByComparingTo("240");
        var monthly=service().dashboard(f.owner,q(Granularity.MONTH),false).period();
        assertThat(monthly.buckets()).hasSize(2);assertThat(monthly.buckets().getFirst().metrics().usageMinutesPerCheckedInUser()).isEqualByComparingTo("180");
        assertThat(monthly.buckets().getLast().dateFrom()).isEqualTo(LocalDate.of(2026,12,1));
        assertThat(monthly.summary()).isEqualTo(weekly.summary());
        var compare=service().compare(f.owner,q(Granularity.WEEK),null,null,Metric.CHECKIN_RATE,Group.LIBRARY,Direction.DESC,true);
        assertThat(compare.ranking()).isEmpty();assertThat(compare.excludedLibraries()).isEqualTo(1);
        assertThat(service().query(f.owner,q(Granularity.MONTH),Metric.CHECKIN_RATE,Group.LIBRARY,null).ranking()).hasSize(1);
    }
    @Test void dailyBucketsMatchDailyDistinctUsersWhileLongerPeriodsDeduplicateIndependently(){
        cloneRoot(1,"COMPLETED");cloneRoot(4,"COMPLETED");cloneRoot(12,"COMPLETED");
        var daily=service().dashboard(f.owner,q(Granularity.DAY),true);
        for(int i=0;i<daily.period().daily().size();i++)assertThat(daily.period().buckets().get(i).metrics()).isEqualTo(daily.period().daily().get(i).metrics());
        assertThat(daily.period().summary().checkedInUserCount()).isEqualTo(1);
        assertThat(daily.period().daily().stream().mapToLong(d->d.metrics().checkedInUserCount()).sum()).isEqualTo(4);
        for(var grain:List.of(Granularity.WEEK,Granularity.MONTH)){
            var other=service().dashboard(f.owner,q(grain),false);
            assertThat(other.period().summary()).isEqualTo(daily.period().summary());
            assertThat(other.period().daily()).isEqualTo(daily.period().daily());
        }
        assertThat(daily.hours().stream().mapToLong(Hour::usageSeconds).sum()).isEqualTo(daily.period().summary().usageSeconds());
        var comparison=service().compare(f.owner,q(Granularity.DAY),null,null,Metric.CHECKED_IN_USERS,Group.LIBRARY,null);
        assertThat(comparison.current().summary().checkedInUserCount()).isEqualTo(1);
        assertThat(comparison.ranking().getFirst().value()).isEqualByComparingTo("1");
    }
    @Test void rootListsHaveMatchingTotalsStablePagesAndNoIdentities(){
        cloneRoot(1,"CANCELLED");cloneRoot(2,"NO_SHOW");cloneRoot(3,"ACTIVE");
        f.writer.update("insert into reservations(reservation_id,parent_id,user_id,seat_id,date,start_time,end_time,status) select ?,reservation_id,user_id,seat_id,date,end_time,end_time+interval '30 min','CANCELLED' from reservations where reservation_id=?",UUID.randomUUID(),root);
        var s=service();var all=s.reservationRecords(f.owner,q(Granularity.DAY),ReservationCohort.ALL,1,2);
        assertThat(all.total()).isEqualTo(4);assertThat(all.items()).hasSize(2);
        assertThat(s.reservationRecords(f.owner,q(Granularity.DAY),ReservationCohort.ALL,2,2).items()).doesNotContainAnyElementsOf(all.items());
        assertThat(s.reservationRecords(f.owner,q(Granularity.DAY),ReservationCohort.CANCELLED,1,20).total()).isEqualTo(1);
        assertThat(s.reservationRecords(f.owner,q(Granularity.DAY),ReservationCohort.DETERMINED,1,20).total()).isEqualTo(2);
        assertThat(s.reservationRecords(f.owner,new Query(day,day,null,999,null),ReservationCohort.ALL,1,20).total()).isZero();
        assertThat(f.json.writeValueAsString(all)).doesNotContain("userId","user_id","email","userNo","password");
        assertThatThrownBy(()->s.reservationRecords(f.owner,q(Granularity.DAY),ReservationCohort.ALL,0,20)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->s.reservationRecords(f.owner,q(Granularity.DAY),ReservationCohort.ALL,1,101)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->new org.springframework.jdbc.core.JdbcTemplate(f.reader).execute("select user_no from users")).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    UUID waitlist(boolean complete,String reason,String source,boolean pending){
        var id=UUID.randomUUID();f.writer.update("insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at) select ?,user_id,seat_id,date,start_time,end_time,?::waitlist_status,'2026-11-19T12:00:00+08:00' from reservations limit 1",id,pending?"NOTIFIED":reason.equals("CONVERTED")?"CONVERTED":"EXPIRED");
        if(complete)f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,to_status,event_type) values(?,'2026-11-19T08:00:00+08:00','WAITING','CREATED')",id);
        for(int i=0;i<2;i++)f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,from_status,to_status,event_type,offered_start_time,offered_end_time,notification_deadline) values(?,'2026-11-19T08:10:00+08:00','WAITING','NOTIFIED','NOTIFIED','10:00','11:00','2026-11-19T08:15:00+08:00')",id);
        if(!pending)f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,from_status,to_status,event_type,terminal_reason,conversion_source,reservation_id) values(?,'2026-11-19T08:12:00+08:00','NOTIFIED',?,'TERMINATED',?,?,?)",id,reason.equals("CONVERTED")?"CONVERTED":"EXPIRED",reason,source,source==null?null:root);
        return id;
    }
    @Test void waitlistDrillUsesTheProcessCohortAndPaginatesEvents(){
        var id=waitlist(true,"CONVERTED","RESERVATION_MATCH",false);
        waitlist(true,"CANCELLED",null,false);var legacy=waitlist(false,"CONVERTED","WAITLIST_CONFIRM",false);waitlist(true,null,null,true);
        var s=service();var p=s.waitlistProcess(f.owner,q(Granularity.DAY));
        assertThat(s.waitlistRecords(f.owner,q(Granularity.DAY),WaitlistCohort.NOTIFIED_TERMINATED,null,null,null,1,20).total()).isEqualTo(p.notifiedConversion().denominator());
        assertThat(s.waitlistRecords(f.owner,q(Granularity.DAY),WaitlistCohort.NOTIFIED_CONVERTED,null,null,"RESERVATION_MATCH",1,20).total()).isEqualTo(1);
        assertThat(s.waitlistRecords(f.owner,q(Granularity.DAY),WaitlistCohort.PENDING_NOTIFIED,null,null,null,1,20).total()).isEqualTo(p.pendingNotifiedCount());
        var unknown=s.waitlistRecords(f.owner,q(Granularity.DAY),WaitlistCohort.INCOMPLETE,null,null,null,1,20);assertThat(unknown.total()).isEqualTo(1);
        // Incomplete processes may have real events, but reason filters never infer complete history.
        assertThat(s.waitlistRecords(f.owner,q(Granularity.DAY),WaitlistCohort.ALL,null,"CONVERTED",null,1,20).total()).isEqualTo(1);
        var events=s.waitlistEvents(f.owner,id,1,2);assertThat(events.total()).isEqualTo(4);assertThat(events.complete()).isTrue();assertThat(events.items()).hasSize(2);
        assertThat(s.waitlistEvents(f.owner,id,2,2).items()).doesNotContainAnyElementsOf(events.items());
        assertThat(s.waitlistEvents(f.owner,legacy,1,100).complete()).isFalse();
        assertThatThrownBy(()->s.waitlistEvents(f.owner,UUID.randomUUID(),1,20)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->s.waitlistRecords(f.owner,q(Granularity.DAY),WaitlistCohort.ALL,null,"SQL",null,1,20)).isInstanceOf(BusinessException.class);
        assertThat(f.json.writeValueAsString(unknown)).doesNotContain("user_id","userId","email");
    }
}
