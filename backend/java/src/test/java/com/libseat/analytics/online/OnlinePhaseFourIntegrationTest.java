package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import static org.assertj.core.api.Assertions.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** Independent hand-calculated expectations, real PostgreSQL and the actual reader role. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OnlinePhaseFourIntegrationTest {
    OnlineFixture f;
    final LocalDate day=LocalDate.of(2026,11,19);
    final UUID a=UUID.randomUUID(),b=UUID.randomUUID(),sa=UUID.randomUUID(),sb=UUID.randomUUID(),u=UUID.randomUUID(),v=UUID.randomUUID();
    @BeforeAll void start(){f=new OnlineFixture();}
    @AfterAll void close(){f.close();}
    @BeforeEach void seed(){
        f.reset();
        f.writer.update("insert into libraries(library_id,name) values(?,'A'),(?,'B')",a,b);
        for(var id:List.of(u,v))f.writer.update("insert into users(user_id,user_no,real_name,password_hash,email) values(?,?,'fixture','fixture',?)",id,id.toString().substring(0,20),id+"@example.test");
        f.writer.update("insert into seats(seat_id,library_id,seat_no,floor,area) values(?,?,'A',1,'QUIET'),(?,?,'B',2,'DISCUSSION')",sa,a,sb,b);
        f.writer.update("update waitlist_collection_config set started_at='2026-11-19T00:00:00+08:00'");
    }
    OnlineAnalyticsService service(){return f.service(Instant.parse("2026-11-22T02:00:00Z"));}
    Query query(){return new Query(day,day.plusDays(1),null,null,null);}
    UUID reservation(UUID seat,UUID user,int days,String start,String end,boolean cancelled,UUID parent){
        var id=UUID.randomUUID();
        f.writer.update("insert into reservations(reservation_id,parent_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at) values(?,?,?,?,?,?,?,?::reservation_status,?,?)",
            id,parent,user,seat,day.plusDays(days),LocalTime.parse(start),LocalTime.parse(end),cancelled?"CANCELLED":"COMPLETED",
            cancelled?null:day.plusDays(days).atTime(LocalTime.parse(start)).atOffset(ZoneOffset.ofHours(8)),
            cancelled?null:day.plusDays(days).atTime(LocalTime.parse(end)).atOffset(ZoneOffset.ofHours(8)));
        return id;
    }
    @Test void usersAreDeduplicatedAcrossDatesAndLibrariesAndRenewalsDoNotAddCancellations(){
        var root=reservation(sa,u,0,"09:00","09:30",false,null);
        reservation(sa,u,0,"09:30","10:00",true,root);
        reservation(sa,u,0,"11:00","11:30",false,null);
        reservation(sb,u,0,"09:00","10:00",false,null);
        reservation(sb,v,0,"11:00","11:30",false,null);
        reservation(sa,u,1,"09:00","09:30",false,null);
        reservation(sa,v,1,"11:00","11:30",true,null);
        var s=service();var data=s.dashboard(f.owner,query(),true);var m=data.period().summary();
        assertThat(data.metadata().metricVersion()).isEqualTo("2.0");
        assertThat(m.checkedInUserCount()).isEqualTo(2);assertThat(m.checkedRootCount()).isEqualTo(5);
        assertThat(m.usageMinutes()).isEqualByComparingTo("180");assertThat(m.usageMinutesPerCheckedInUser()).isEqualByComparingTo("90");
        assertThat(m.rootCancellationNumerator()).isEqualTo(1);assertThat(m.rootCancellationDenominator()).isEqualTo(6);
        assertThat(m.rootCancellationRate()).isEqualByComparingTo("0.16666667");
        assertThat(data.period().daily()).extracting(d->d.metrics().checkedInUserCount()).containsExactly(2L,1L);
        var perLibrary=s.query(f.owner,query(),Metric.CHECKED_IN_USERS,Group.LIBRARY,null);
        assertThat(perLibrary.ranking()).extracting(RankingItem::value).containsExactly(new java.math.BigDecimal("2"),new java.math.BigDecimal("1"));
        var scoped=s.dashboard(f.owner,new Query(day,day.plusDays(1),a,1,"QUIET"),false);
        assertThat(scoped.period().summary().checkedInUserCount()).isEqualTo(1);
        assertThat(scoped.period().daily()).extracting(d->d.metrics().checkedInUserCount()).containsExactly(1L,1L);
        var comparison=s.compare(f.owner,new Query(day.plusDays(1),day.plusDays(1),null,null,null),day,day,Metric.ROOT_CANCELLATION_RATE,Group.LIBRARY,null);
        assertThat(comparison.changes().get(Metric.ROOT_CANCELLATION_RATE).percentagePoints()).isEqualByComparingTo("50");
        assertThat(comparison.changes().get(Metric.CHECKED_IN_USERS).delta()).isEqualByComparingTo("-1");
        assertThat(comparison.changes().get(Metric.USAGE_MINUTES_PER_CHECKED_IN_USER).percentagePoints()).isNull();
        assertThat(comparison.changes().get(Metric.USAGE_MINUTES_PER_CHECKED_IN_USER).delta()).isEqualByComparingTo("-45");
        assertThat(s.query(f.owner,query(),Metric.USAGE_MINUTES_PER_CHECKED_IN_USER,Group.LIBRARY,null).ranking()).allMatch(RankingItem::smallSample);
        assertThat(f.json.writeValueAsString(data)).doesNotContain(u.toString(),v.toString(),"user_id");
        var zero=s.dashboard(f.owner,new Query(day.minusDays(1),day.minusDays(1),null,null,null),false).period().summary();
        assertThat(zero.checkedInUserCount()).isZero();assertThat(zero.usageMinutesPerCheckedInUser()).isNull();assertThat(zero.rootCancellationRate()).isNull();
    }
    UUID waitlist(UUID seat,String state){
        var id=UUID.randomUUID();f.writer.update("insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at) values(?,?,?,?,'09:00','12:00',?::waitlist_status,'2026-11-19T12:00:00+08:00')",id,u,seat,day,state);return id;
    }
    void event(UUID id,int minute,String type,String reason,String source){
        var at=day.atTime(8,0).plusMinutes(minute).atOffset(ZoneOffset.ofHours(8));
        f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,from_status,to_status,event_type,terminal_reason,conversion_source,offered_start_time,offered_end_time,notification_deadline) values(?,?,?,?,?,?,?,'09:00','12:00',?)",
            id,at,type.equals("CREATED")?null:reason!=null && reason.equals("WAIT_EXPIRED")?"WAITING":"NOTIFIED",type.equals("CREATED")?"WAITING":type.equals("NOTIFIED")?"NOTIFIED":reason.equals("CONVERTED")?"CONVERTED":"EXPIRED",type,reason,source,at.plusMinutes(5));
    }
    @Test void processCohortsCountRepeatedNotificationsOnceAndExcludeUnknownHistory(){
        var reasons=Arrays.asList("CONVERTED","CONVERTED","CANCELLED","OFFER_EXPIRED","WAIT_EXPIRED","INELIGIBLE",null,"CONVERTED",null,"CANCELLED","CONVERTED");
        for(int i=0;i<reasons.size();i++){
            String reason=reasons.get(i);var id=waitlist(sa,reason==null?(i==6?"NOTIFIED":"EXPIRED"):reason.equals("CONVERTED")?"CONVERTED":"EXPIRED");
            if(i!=7 && i!=8)event(id,0,"CREATED",null,null);
            if(i<=3 || i==6 || i==7){event(id,10,"NOTIFIED",null,null);if(i==0)event(id,20,"NOTIFIED",null,null);}
            if(reason!=null)event(id,i<6?30+i*10:i==7?30:i==9?90:100,"TERMINATED",reason,reason.equals("CONVERTED")?(i==0?"WAITLIST_CONFIRM":"RESERVATION_MATCH"):null);
        }
        var p=service().waitlistProcess(f.owner,query());
        assertThat(p.coverage().completeCount()).isEqualTo(9);assertThat(p.coverage().incompleteCount()).isEqualTo(2);
        assertThat(p.coverage().reasonCodes()).containsExactly("INCOMPLETE_PROCESS");
        assertThat(p.notifiedConversion().denominator()).isEqualTo(4);assertThat(p.notifiedConversion().numerator()).isEqualTo(2);
        assertThat(p.notifiedConversion().rate()).isEqualByComparingTo("0.5");assertThat(p.notifiedConversion().sources()).isEqualTo(new ConversionSources(1,1));
        assertThat(p.pendingNotifiedCount()).isEqualTo(1);
        assertThat(p.terminalReasons()).contains(new ReasonCount("CONVERTED",3),new ReasonCount("CANCELLED",2),new ReasonCount("WAIT_EXPIRED",1),new ReasonCount("OFFER_EXPIRED",1),new ReasonCount("INELIGIBLE",1));
        assertThat(p.creationToTermination().sampleCount()).isEqualTo(8);assertThat(p.creationToTermination().averageMinutes()).isEqualByComparingTo("65");
        assertThat(p.creationToConversion().sampleCount()).isEqualTo(3);assertThat(p.creationToConversion().averageMinutes()).isEqualByComparingTo("56.66666667");
        var empty=service().waitlistProcess(f.owner,new Query(day,day,b,2,"DISCUSSION"));
        assertThat(empty.notifiedConversion().rate()).isNull();assertThat(empty.creationToTermination().averageMinutes()).isNull();assertThat(empty.terminalReasons()).isEmpty();
        assertThat(empty.coverage().reasonCodes()).contains("NO_COMPLETE_SAMPLES");
        assertThat(service().waitlistProcess(f.owner,new Query(day.minusDays(1),day.minusDays(1),null,null,null)).coverage().reasonCodes()).contains("BEFORE_COLLECTION");
        // A terminal event after the cutoff cannot settle an earlier snapshot.
        f.writer.update("update waitlist_events set occurred_at='2026-11-23T08:00:00+08:00' where event_type='TERMINATED'");
        assertThat(service().waitlistProcess(f.owner,query()).notifiedConversion().denominator()).isZero();
        assertThat(service().waitlistProcess(f.owner,query()).pendingNotifiedCount()).isEqualTo(5);
    }
    void migrate(){
        var script=new ResourceDatabasePopulator(new ClassPathResource("db/migrations/20261207_waitlist_process.sql"));
        script.execute(f.writer.getDataSource());
    }
    @Test void existingDatabaseUpgradeIsRepeatableAndDoesNotInferHistory(){
        var id=waitlist(sa,"EXPIRED");
        f.writer.execute("drop table waitlist_events,waitlist_collection_config");
        migrate();var start=f.writer.queryForObject("select started_at from waitlist_collection_config",OffsetDateTime.class);
        migrate();assertThat(f.writer.queryForObject("select started_at from waitlist_collection_config",OffsetDateTime.class)).isEqualTo(start);
        assertThat(f.writer.queryForObject("select count(*) from waitlist_events",Long.class)).isZero();
        event(id,10,"TERMINATED","WAIT_EXPIRED",null);
        assertThatThrownBy(()->event(id,20,"TERMINATED","CANCELLED",null)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        var grants=new ResourceDatabasePopulator(new ClassPathResource("db/analytics/01_reader.sql"));
        grants.setSeparator(org.springframework.jdbc.datasource.init.ScriptUtils.EOF_STATEMENT_SEPARATOR);grants.execute(f.writer.getDataSource());
        var result=service().waitlistProcess(f.owner,query());
        assertThat(result.coverage().incompleteCount()).isEqualTo(1);assertThat(result.terminalReasons()).isEmpty();
        var reader=new JdbcTemplate(f.reader);
        assertThatThrownBy(()->reader.execute("delete from waitlist_events")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->reader.execute("update waitlist_collection_config set started_at=now()")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        f.writer.update("delete from waitlists where waitlist_id=?",id);
        assertThat(f.writer.queryForObject("select count(*) from waitlist_events",Long.class)).isZero();
    }
}
