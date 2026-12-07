package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import static org.assertj.core.api.Assertions.*;
import com.libseat.dto.reservation.*;
import com.libseat.dto.waitlist.JoinWaitlistRequest;
import com.libseat.service.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.test.context.*;

@SpringBootTest(properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","analytics.enabled=true","analytics.mode=online","ai.enabled=false","ai.knowledge.enabled=false"})
@ActiveProfiles("prod") @Import(OnlineConcurrentWorkflowIntegrationTest.Time.class)
class OnlineConcurrentWorkflowIntegrationTest {
    static OnlineFixture f;static final Instant NOW=Instant.parse("2026-12-07T01:00:00Z");static final LocalDate DAY=LocalDate.of(2026,12,7);
    @TestConfiguration static class Time {@Bean @Primary Clock workflowClock(){return Clock.fixed(NOW,ZoneId.of("Asia/Shanghai"));}}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){f=new OnlineFixture();r.add("spring.datasource.url",f.db::getJdbcUrl);r.add("spring.datasource.username",f.db::getUsername);r.add("spring.datasource.password",f.db::getPassword);r.add("analytics.url",f.db::getJdbcUrl);r.add("analytics.user",()->"online_test_reader");r.add("analytics.password",()->"fixture-only");}
    @AfterAll static void close(){if(f!=null)f.close();}
    @Autowired ReservationService booking;@Autowired WaitlistService queue;@Autowired OnlineAnalyticsService analytics;
    CreateReservationRequest slot(UUID seat){var q=new CreateReservationRequest();q.setSeatId(seat);q.setDate(DAY);q.setStartTime(LocalTime.of(10,0));q.setEndTime(LocalTime.of(11,0));return q;}
    @Test void snapshotsRemainConsistentDuringRenewalCheckoutAndBothWaitlistConversions()throws Exception {
        f.reset();UUID library=UUID.randomUUID(),seat=UUID.randomUUID(),second=UUID.randomUUID(),owner=UUID.randomUUID(),guest=UUID.randomUUID(),renewUser=UUID.randomUUID();
        f.writer.update("insert into libraries(library_id,name) values(?,'Concurrent fixture')",library);
        for(var id:List.of(f.owner,owner,guest,renewUser))f.writer.update("insert into users(user_id,user_no,real_name,password_hash,email,role,status) values(?,?,'fixture','fixture',?,?::user_role,'ACTIVE')",id,id.toString().substring(0,20),id+"@fixture.invalid",id.equals(f.owner)?"ADMIN":"STUDENT");
        for(var id:List.of(seat,second))f.writer.update("insert into seats(seat_id,library_id,seat_no,floor,area) values(?,?,?,0,'QUIET')",id,library,id.toString().substring(0,20));
        f.writer.execute("insert into system_rules(library_id) values(null)");f.writer.update("update waitlist_collection_config set started_at='2026-12-07T00:00:00+08:00'");
        var start=new CountDownLatch(1);var q=new Query(DAY,DAY,library,null,null);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var renew=pool.submit(()->{start.await();for(int i=0;i<10;i++){
                UUID id=UUID.randomUUID();f.writer.update("insert into reservations(reservation_id,user_id,seat_id,date,start_time,end_time,status,checkin_at) values(?,?,?,'2026-12-07','08:40','09:10','CHECKED_IN','2026-12-07T08:40:00+08:00')",id,renewUser,second);
                var request=new RenewRequest();request.setNewEndTime(LocalTime.of(9,40));booking.renew(renewUser,id,request);booking.checkout(renewUser,id);
            }return null;});
            var waits=pool.submit(()->{start.await();for(int i=0;i<10;i++){
                var blocker=booking.createReservation(guest,slot(seat));var request=new JoinWaitlistRequest();request.setSeatId(seat);request.setDate(DAY);request.setStartTime(LocalTime.of(10,0));request.setEndTime(LocalTime.of(11,0));
                var wait=queue.joinWaitlist(owner,request);booking.cancelReservation(guest,blocker.id(),null);
                var converted=i%2==0?queue.convert(owner,wait.id()):booking.createReservation(owner,slot(seat));booking.cancelReservation(owner,converted.id(),null);
            }return null;});
            var read=pool.submit(()->{start.countDown();for(int i=0;i<30;i++){
                var snapshot=analytics.dashboard(f.owner,q,true);var metrics=snapshot.period().summary();
                assertThat(snapshot.hours().stream().mapToLong(Hour::usageSeconds).sum()).isEqualTo(metrics.usageSeconds());
                assertThat(metrics.checkedInUserCount()).isBetween(0L,1L);assertThat(snapshot.period().periodStatus()).isEqualTo(PeriodStatus.IN_PROGRESS);
            }return null;});
            renew.get(30,TimeUnit.SECONDS);waits.get(30,TimeUnit.SECONDS);read.get(30,TimeUnit.SECONDS);
        }
        var result=analytics.dashboard(f.owner,q,true).period().summary();assertThat(result.rootReservationCount()).isEqualTo(30);assertThat(result.checkedInUserCount()).isEqualTo(1);assertThat(result.usageSeconds()).isEqualTo(12000);
        var process=analytics.waitlistProcess(f.owner,q);assertThat(process.notifiedConversion().denominator()).isEqualTo(10);assertThat(process.notifiedConversion().sources()).isEqualTo(new ConversionSources(5,5));
        assertThat(f.writer.queryForObject("select count(*) from (select waitlist_id from waitlist_events where event_type='TERMINATED' group by waitlist_id having count(*)<>1) x",Long.class)).isZero();
    }
}
