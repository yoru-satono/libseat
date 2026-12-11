package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import static org.assertj.core.api.Assertions.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import com.libseat.ai.report.ReportContent;

/** The new tool and report use the real reader role, not reconstructed model facts. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OnlineTrendsIntegrationTest {
    OnlineFixture f;
    final LocalDate monday=LocalDate.of(2026,11,16);
    final Instant cutoff=Instant.parse("2026-11-23T02:00:00Z");
    @BeforeAll void start(){f=new OnlineFixture();}
    @AfterAll void stop(){f.close();}
    @BeforeEach void seed() throws Exception {f.load(f.document("cases.json").path("cases").get(0));}
    @Test void trendMetricScopeAndEmptyResultsMatchDailyKernelFacts(){
        var s=f.service(cutoff);var q=new Query(monday,monday.plusDays(6),null,null,null);
        var daily=s.dashboard(f.owner,q,false).period();
        for(var metric:Metric.values()) {
            var result=s.trends(f.owner,q,metric);
            assertThat(result.period()).isEqualTo(daily);assertThat(result.metadata().asOf()).isEqualTo(cutoff);
            for(var fact:result.facts())for(var sample:fact.samples())assertThat(sample.value()).isEqualByComparingTo(daily.daily().stream().filter(d->d.businessDate().equals(sample.date())).findFirst().orElseThrow().metrics().value(metric));
        }
        var empty=s.trends(f.owner,new Query(monday,monday.plusDays(6),null,99,null),Metric.CHECKED_IN_USERS);
        assertThat(empty.facts()).isEmpty();assertThat(empty.reasonCodes()).contains("NO_BUSINESS_RECORDS");
        assertThatThrownBy(()->s.trends(UUID.randomUUID(),q,Metric.ROOT_RESERVATIONS)).isInstanceOf(com.libseat.exception.BusinessException.class);
        assertThatThrownBy(()->s.trends(f.owner,new Query(monday,monday.plusDays(6),UUID.randomUUID(),null,null),Metric.ROOT_RESERVATIONS)).isInstanceOf(com.libseat.exception.BusinessException.class);
    }
    @Test void twoWeeksMetricsTrendsAndProcessStayInOneSnapshotAndReleaseBeforeWriting(){
        UUID wait=UUID.randomUUID();
        f.writer.update("insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at) select ?,user_id,seat_id,date,start_time,end_time,'NOTIFIED','2026-11-19T12:00:00+08:00' from reservations limit 1",wait);
        f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,to_status,event_type) values(?,'2026-11-19T08:00:00+08:00','WAITING','CREATED')",wait);
        f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,from_status,to_status,event_type,offered_start_time,offered_end_time,notification_deadline) values(?,'2026-11-19T08:10:00+08:00','WAITING','NOTIFIED','NOTIFIED','10:00','11:00','2026-11-19T08:15:00+08:00')",wait);
        var calls=new AtomicInteger();
        Clock clock=new Clock(){public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId z){return this;}
            public Instant instant(){if(calls.incrementAndGet()==2){
                f.writer.execute("update reservations set status='CANCELLED'");
                f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,from_status,to_status,event_type,terminal_reason) values(?,'2026-11-19T08:20:00+08:00','NOTIFIED','EXPIRED','TERMINATED','CANCELLED')",wait);
                f.writer.update("update waitlists set status='EXPIRED' where waitlist_id=?",wait);
            }return cutoff;}};
        var tree=f.json.valueToTree(f.service(clock,id->{}).reportV2(f.owner,monday,null,null,null));
        assertThat(tree.path("current").path("summary").path("checkedRootCount").asLong()).isEqualTo(1);
        assertThat(tree.path("currentWaitlist").path("pendingNotifiedCount").asLong()).isEqualTo(1);
        assertThat(tree.path("currentWaitlist").path("notifiedConversion").path("denominator").asLong()).isZero();
        assertThat(f.writer.queryForObject("select status::text from waitlists where waitlist_id=?",String.class,wait)).isEqualTo("EXPIRED");
        assertThat(tree.path("changes")).hasSize(8);
        for(String key:List.of("currentTrends","previousTrends")){
            assertThat(tree.path(key)).hasSize(8);
            for(var trend:tree.path(key))assertThat(trend.path("metadata").path("asOf")).isEqualTo(tree.path("metadata").path("asOf"));
        }
        for(String key:List.of("currentWaitlist","previousWaitlist"))assertThat(tree.path(key).path("metadata").path("asOf")).isEqualTo(tree.path("metadata").path("asOf"));
        assertThat(f.reader.getHikariPoolMXBean().getActiveConnections()).isZero();
        var document=ReportContent.buildV2(tree);assertThat(document.metrics()).hasSize(8);assertThat(document.trends()).hasSize(4);
        assertThat(document.allowedSuggestions()).doesNotContain("CHECK_WAITLIST","CHECK_NOSHOW","CHECK_PUBLICATION");
        assertThat(document.facts()).anyMatch(fact->fact.id().startsWith("P_current_")).anyMatch(fact->fact.id().startsWith("T_"));
    }
}
