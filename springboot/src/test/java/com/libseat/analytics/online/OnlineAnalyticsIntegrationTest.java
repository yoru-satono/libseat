package com.libseat.analytics.online;

import static com.libseat.analytics.online.OnlineAnalytics.*;
import static org.assertj.core.api.Assertions.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;
import com.libseat.exception.BusinessException;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OnlineAnalyticsIntegrationTest {
    OnlineFixture f;
    @BeforeAll void start(){f=new OnlineFixture();}
    @AfterAll void close(){f.close();}
    Stream<JsonNode> cases() throws Exception {
        var cases=new ArrayList<JsonNode>(); f.document("cases.json").path("cases").forEach(cases::add);f.document("extensions.json").path("cases").forEach(cases::add);return cases.stream();
    }
    @ParameterizedTest(name="{0}") @MethodSource("cases")
    void goldenSnapshots(JsonNode c) {
        f.load(c);var service=f.service(OffsetDateTime.parse(c.path("as_of").asString()).toInstant());
        var result=service.dashboard(f.owner,OnlineFixture.query(c),true);var m=result.period().summary();var e=c.path("expected_metrics");
        assertThat(m.rootReservationCount()).isEqualTo(e.path("root_reservation_count").asLong());
        assertThat(m.activeRootCount()).isEqualTo(e.path("active_root_count").asLong());
        assertThat(m.cancelledRootCount()).isEqualTo(e.path("cancelled_root_count").asLong());
        assertThat(m.pendingWaitlistCount()).isEqualTo(e.path("pending_waitlist_count").asLong());
        assertThat(m.usageSeconds()).isEqualTo(e.path("usage_seconds").asLong());
        assertThat(m.usageMinutes()).isCloseTo(e.path("usage_minutes").decimalValue(),org.assertj.core.data.Offset.offset(new java.math.BigDecimal("0.000000009")));
        for(var metric:List.of(Metric.CHECKIN_RATE,Metric.NO_SHOW_RATE,Metric.WAITLIST_CONVERSION_RATE)) {
            String key=switch(metric){case CHECKIN_RATE->"checkin_rate";case NO_SHOW_RATE->"no_show_rate";default->"waitlist_conversion_rate";};
            var rate=e.path(key);assertThat(m.numerator(metric)).isEqualTo(rate.path("numerator").asLong());assertThat(m.denominator(metric)).isEqualTo(rate.path("denominator").asLong());
            if(rate.path("value").isNull()) assertThat(m.value(metric)).isNull();else assertThat(m.value(metric)).isEqualByComparingTo(rate.path("value").decimalValue());
        }
        assertThat(result.hours()).hasSize(24);assertThat(result.hours().stream().mapToLong(Hour::usageSeconds).sum()).isEqualTo(m.usageSeconds());
        if(c.has("expected_hours")) for(int h=0;h<24;h++) assertThat(result.hours().get(h).usageSeconds()).isEqualTo(c.path("expected_hours").get(h).asLong());
        assertThat(result.period().quality().status()).isEqualTo(c.has("expected_warnings")?"WARN":"PASS");
        assertThat(result.metadata().asOf()).isEqualTo(OffsetDateTime.parse(c.path("as_of").asString()).toInstant());
        if(c.has("expected_by_library")) for(var group:c.path("expected_by_library").properties()) {
            var q=OnlineFixture.query(c);var scoped=service.dashboard(f.owner,new Query(q.dateFrom(),q.dateTo(),UUID.fromString(group.getKey()),0,"QUIET"),false);
            assertThat(scoped.period().summary().checkinRate()).isEqualByComparingTo(group.getValue().path("checkin_rate").path("value").decimalValue());
        }
    }
    JsonNode sample(String name) throws Exception {for(var c:f.document("extensions.json").path("cases"))if(c.path("case_id").asString().equals(name))return c;throw new IllegalArgumentException(name);}
    @Test void comparisonRankingAndPolicies() throws Exception {
        var c=sample("weighted_libraries");f.load(c);var s=f.service(Instant.parse("2026-11-20T12:00:00Z"));var q=OnlineFixture.query(c);
        var r=s.compare(f.owner,q,null,null,Metric.CHECKIN_RATE,Group.LIBRARY,Direction.DESC);
        assertThat(r.comparable()).isTrue();assertThat(r.ranking()).hasSize(2);assertThat(r.ranking().getFirst().smallSample()).isTrue();
        assertThat(r.changes().get(Metric.CHECKIN_RATE).reasonCode()).isEqualTo("ZERO_DENOMINATOR");
        assertThat(r.changes().get(Metric.ROOT_RESERVATIONS).reasonCode()).isEqualTo("ZERO_BASELINE");
        var today=f.service(Instant.parse("2026-11-19T02:30:00Z")).compare(f.owner,q,null,null,null,Group.LIBRARY,null);
        assertThat(today.comparable()).isFalse();assertThat(today.ranking()).isEmpty();assertThat(today.comparisonReason()).isEqualTo("PERIOD_IN_PROGRESS");
        assertThat(today.changes().values()).allMatch(Objects::isNull);
        assertThatThrownBy(()->s.dashboard(f.owner,new Query(LocalDate.of(2027,1,1),LocalDate.of(2027,1,1),null,null,null),false)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("FUTURE_BUSINESS_DATE"));
        for(String name:List.of("sample_19","sample_20")) {var data=sample(name);f.load(data);var ranked=s.query(f.owner,OnlineFixture.query(data),Metric.CHECKIN_RATE,Group.LIBRARY,null);assertThat(ranked.ranking().getFirst().smallSample()).isEqualTo(name.equals("sample_19"));}
    }
    @Test void readerPrivilegesAndFaultIsolation() throws Exception {
        var c=sample("cross_hour");f.load(c);var reader=new JdbcTemplate(f.reader);
        for(String sql:List.of("update reservations set status='CANCELLED'","select email from users","select qr_token from seats","create table public.forbidden(id int)")) assertThatThrownBy(()->reader.execute(sql)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(reader.queryForObject("select count(user_id) from users",Long.class)).isEqualTo(1);
        var s=f.service(Instant.parse("2026-11-20T12:00:00Z"));assertThatThrownBy(()->s.dashboard(UUID.randomUUID(),OnlineFixture.query(c),false)).isInstanceOf(BusinessException.class);
        f.writer.update("update reservations set checkin_at=null");
        assertThatThrownBy(()->s.dashboard(f.owner,OnlineFixture.query(c),false)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_DATA_INVALID"));
        assertThat(f.writer.queryForObject("select count(*) from reservations",Long.class)).isEqualTo(1);
    }
    @Test void recursivePlannerSettingIsLocalToTheRealServiceTransactionAndResetsAfterSuccessOrFailure()throws Exception {
        var fixture=sample("cross_hour");f.load(fixture);String original=new JdbcTemplate(f.reader).queryForObject("show recursive_worktable_factor",String.class);
        var observed=new OnlineAnalyticsDataSource(f.reader);var jdbc=new JdbcTemplate(observed);var checks=new java.util.concurrent.atomic.AtomicInteger();
        Clock checkedClock=new Clock(){
            public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");}public Clock withZone(ZoneId zone){return this;}
            public Instant instant(){
                assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                var settings=jdbc.queryForMap("select current_setting('recursive_worktable_factor') factor,current_setting('transaction_read_only') readonly,current_setting('transaction_isolation') isolation");
                assertThat(settings).containsEntry("factor","1").containsEntry("readonly","on").containsEntry("isolation","repeatable read");checks.incrementAndGet();return Instant.parse("2026-11-20T12:00:00Z");
            }
        };
        var service=new OnlineAnalyticsService(observed,new OnlineAnalyticsConfiguration().onlineAnalyticsTransactionManager(observed),checkedClock,id->{},new io.micrometer.core.instrument.simple.SimpleMeterRegistry(),20);
        for(boolean invalid:List.of(false,true)){
            if(invalid)f.writer.execute("update reservations set checkin_at=null");
            if(invalid)assertThatThrownBy(()->service.dashboard(f.owner,OnlineFixture.query(fixture),true)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_DATA_INVALID"));
            else assertThat(service.dashboard(f.owner,OnlineFixture.query(fixture),true).period().summary().checkedRootCount()).isEqualTo(1);
            assertThat(f.reader.getHikariPoolMXBean().getActiveConnections()).isZero();
            try(var one=f.reader.getConnection();var two=f.reader.getConnection()){
                for(var c:List.of(one,two))assertThat(new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(c,true)).queryForObject("show recursive_worktable_factor",String.class)).isEqualTo(original);
            }
        }
        assertThat(checks.get()).isGreaterThanOrEqualTo(2);
    }
    @Test void snapshotIsStableAcrossConcurrentBusinessCommit() throws Exception {
        var c=sample("cross_hour");f.load(c);var changed=new java.util.concurrent.atomic.AtomicBoolean();
        Clock clock=new Clock(){public ZoneId getZone(){return ZoneId.of("Asia/Shanghai");} public Clock withZone(ZoneId z){return this;}
            public Instant instant(){if(changed.compareAndSet(false,true))f.writer.execute("update reservations set status='CANCELLED'");return Instant.parse("2026-11-20T12:00:00Z");}};
        var result=f.service(clock,id->{}).dashboard(f.owner,OnlineFixture.query(c),false);
        assertThat(result.period().summary().checkedRootCount()).isEqualTo(1);
        assertThat(result.period().summary().cancelledRootCount()).isZero();
        assertThat(f.writer.queryForObject("select status::text from reservations",String.class)).isEqualTo("CANCELLED");
    }
    @Test void cyclesAndMalformedIntervalsAreRejected() throws Exception {
        var c=sample("microsecond_chain");f.load(c);var s=f.service(Instant.parse("2026-11-20T12:00:00Z"));
        f.writer.update("update reservations set parent_id=? where reservation_id=?",OnlineFixture.uuid(c.path("reservations").get(1),"reservation_id"),OnlineFixture.uuid(c.path("reservations").get(0),"reservation_id"));
        assertThatThrownBy(()->s.dashboard(f.owner,OnlineFixture.query(c),false)).isInstanceOfSatisfying(BusinessException.class,e->{
            assertThat(e.getReason()).isEqualTo("ANALYTICS_DATA_INVALID");assertThat(e.getDetails().toString()).contains("RENEWAL_CYCLE");});
        f.load(sample("cross_hour"));f.writer.execute("update reservations set end_time=start_time");
        assertThatThrownBy(()->s.dashboard(f.owner,OnlineFixture.query(c),false)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getDetails().toString()).contains("INVALID_INTERVAL"));
    }
    @Test void missingParentAndDuplicateKeysArePreventedByBusinessSchema() throws Exception {
        var c=sample("cross_hour");f.load(c);
        assertThatThrownBy(()->f.writer.update("update reservations set parent_id=?",UUID.randomUUID())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->f.writer.execute("insert into reservations select * from reservations")).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
    @Test void changedParentDateCannotHideOutsideSelectedWindow() throws Exception {
        var c=sample("microsecond_chain");f.load(c);
        f.writer.update("update reservations set date=date-1 where parent_id is null");
        assertThatThrownBy(()->f.service(Instant.parse("2026-11-20T12:00:00Z")).dashboard(f.owner,OnlineFixture.query(c),false))
            .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getDetails().toString()).contains("CHAIN_IDENTITY_MISMATCH"));
    }
    @Test void accessIsRecheckedBeforeDelivery() throws Exception {
        var c=sample("cross_hour");f.load(c);var checks=new java.util.concurrent.atomic.AtomicInteger();
        var service=f.service(Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"),ZoneOffset.UTC),id->{if(checks.incrementAndGet()>1)throw new BusinessException(com.libseat.common.ErrorCode.FORBIDDEN);});
        assertThatThrownBy(()->service.dashboard(f.owner,OnlineFixture.query(c),false)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getErrorCode()).isEqualTo(com.libseat.common.ErrorCode.FORBIDDEN));
    }
    @Test void sixConcurrentRequestsAreBoundedAndPermitsReturnAfterFailure() throws Exception {
        var c=sample("cross_hour");f.load(c);var entered=new CountDownLatch(5);var release=new CountDownLatch(1);
        var observed=new OnlineAnalyticsDataSource(f.reader);
        var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(observed){
            @Override protected void doBegin(Object transaction,org.springframework.transaction.TransactionDefinition definition){
                entered.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("test barrier timed out");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}super.doBegin(transaction,definition);
            }};
        var metrics=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var service=new OnlineAnalyticsService(observed,manager,Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"),ZoneOffset.UTC),id->{},metrics,20);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var jobs=new ArrayList<Future<?>>();for(int i=0;i<5;i++)jobs.add(pool.submit(()->service.dashboard(f.owner,OnlineFixture.query(c),false)));
            try{assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(()->service.dashboard(f.owner,OnlineFixture.query(c),false)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_BUSY"));
                assertThat(metrics.get("libseat.analytics.requests").tags("operation","dashboard","outcome","busy","reason","ANALYTICS_BUSY").counter().count()).isEqualTo(1);
                assertThat(metrics.get("libseat.analytics.duration").tags("operation","dashboard","outcome","busy","reason","ANALYTICS_BUSY").timer().count()).isEqualTo(1);
            }finally{release.countDown();}
            for(var job:jobs)job.get(10,TimeUnit.SECONDS);
        }
        assertThat(service.dashboard(f.owner,OnlineFixture.query(c),false).period().summary().rootReservationCount()).isEqualTo(1);
    }
    @Test void statementTimeoutAndBrokenConnectionDoNotAffectWrites() throws Exception {
        var c=sample("cross_hour");f.load(c);
        var manager=new org.springframework.jdbc.datasource.DataSourceTransactionManager(f.reader);
        var template=new org.springframework.transaction.support.TransactionTemplate(manager);
        template.setReadOnly(true);assertThatThrownBy(()->template.execute(status->{var jdbc=new JdbcTemplate(f.reader);jdbc.execute("set local statement_timeout='25ms'");jdbc.execute("select pg_sleep(1)");return null;})).isInstanceOf(org.springframework.dao.QueryTimeoutException.class);
        var bad=new org.springframework.jdbc.datasource.DriverManagerDataSource("jdbc:postgresql://127.0.0.1:1/unavailable?connectTimeout=1","fixture","fixture");
        var service=new OnlineAnalyticsService(bad,new org.springframework.jdbc.datasource.DataSourceTransactionManager(bad),Clock.systemUTC(),id->{},new io.micrometer.core.instrument.simple.SimpleMeterRegistry(),20);
        assertThatThrownBy(()->service.dashboard(f.owner,OnlineFixture.query(c),false)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_UNAVAILABLE"));
        f.writer.execute("update reservations set status='CANCELLED'");assertThat(f.writer.queryForObject("select count(*) from reservations where status='CANCELLED'",Long.class)).isEqualTo(1);
    }
    @Test void saturatedPoolIsBusyRatherThanAnUnavailableDatabase() throws Exception {
        f.load(sample("cross_hour"));
        try(var one=f.reader.getConnection();var two=f.reader.getConnection()){
            assertThatThrownBy(()->f.service(Instant.parse("2026-11-20T12:00:00Z")).filters(f.owner))
                .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_BUSY"));
        }
        assertThat(f.service(Instant.parse("2026-11-20T12:00:00Z")).filters(f.owner).libraries()).hasSize(1);
    }
    @Test void actualPoolTimeoutRemainsBusyAfterAConnectionIsReleasedBeforeTheCatch()throws Exception {
        f.load(sample("cross_hour"));
        try(var one=f.reader.getConnection();var two=f.reader.getConnection()){
            var adapter=org.mockito.Mockito.mock(com.zaxxer.hikari.HikariDataSource.class,org.mockito.AdditionalAnswers.delegatesTo(f.reader));
            org.mockito.Mockito.doAnswer(call->{
                try{return f.reader.getConnection();}catch(java.sql.SQLException failure){one.close();throw failure;}
            }).when(adapter).getConnection();
            var observed=new OnlineAnalyticsDataSource(adapter);var metrics=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
            var failures=new ArrayList<OnlineAnalyticsDiagnostics.Failure>();
            var service=new OnlineAnalyticsService(observed,new org.springframework.jdbc.datasource.DataSourceTransactionManager(observed),Clock.systemUTC(),id->{},metrics,20,new OnlineAnalyticsDiagnostics(metrics,failures::add));
            assertThatThrownBy(()->service.filters(f.owner)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_BUSY"));
            assertThat(f.reader.getHikariPoolMXBean().getActiveConnections()).isEqualTo(1);
            assertThat(failures).singleElement().satisfies(failure->{assertThat(failure.stage()).isEqualTo("acquire");assertThat(failure.timings()).doesNotContainKey("hold");});
            assertThat(OnlineAnalyticsDiagnostics.current()).isNull();
        }
        assertThat(f.reader.getHikariPoolMXBean().getActiveConnections()).isZero();
    }
    @Test void realAuthenticationFailureStaysUnavailableAndBusinessWritesStillWork()throws Exception {
        f.load(sample("cross_hour"));
        var bad=new org.springframework.jdbc.datasource.DriverManagerDataSource(f.db.getJdbcUrl(),"online_test_reader","wrong-fixture-password");
        var observed=new OnlineAnalyticsDataSource(bad);var metrics=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();var failures=new ArrayList<OnlineAnalyticsDiagnostics.Failure>();
        var service=new OnlineAnalyticsService(observed,new org.springframework.jdbc.datasource.DataSourceTransactionManager(observed),Clock.systemUTC(),id->{},metrics,20,new OnlineAnalyticsDiagnostics(metrics,failures::add));
        assertThatThrownBy(()->service.filters(f.owner)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_UNAVAILABLE"));
        assertThat(failures).singleElement().satisfies(failure->assertThat(failure.causes()).anyMatch(c->"28P01".equals(c.sqlState())));
        f.writer.execute("update reservations set status='CANCELLED'");assertThat(f.writer.queryForObject("select count(*) from reservations where status='CANCELLED'",Integer.class)).isEqualTo(1);
        assertThat(OnlineAnalyticsDiagnostics.current()).isNull();
    }
    @Test void cancelledSlowReadReleasesItsConnectionAndAdmissionWithinStatementDeadline() throws Exception {
        f.load(sample("cross_hour"));
        var metrics=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var observed=new OnlineAnalyticsDataSource(f.reader);
        var service=new OnlineAnalyticsService(observed,new org.springframework.jdbc.datasource.DataSourceTransactionManager(observed),Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"),ZoneOffset.UTC),id->{},metrics,20);
        // Delay only this isolated reader, using a real server-side SELECT and the unchanged five-second timeout.
        f.writer.execute("create function phase7_slow_library() returns boolean language plpgsql as $$ begin perform pg_sleep(10); return true; end $$");
        f.writer.execute("alter table libraries enable row level security");
        f.writer.execute("create policy phase7_slow_library on libraries using (phase7_slow_library())");
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var pending=executor.submit(()->service.filters(f.owner));
            try {
                long startedDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);boolean sleeping=false;
                while(System.nanoTime()<startedDeadline){
                    sleeping=Boolean.TRUE.equals(f.writer.queryForObject("select exists(select 1 from pg_stat_activity where usename='online_test_reader' and wait_event='PgSleep')",Boolean.class));
                    if(sleeping)break;java.util.concurrent.locks.LockSupport.parkNanos(10_000_000);
                }
                assertThat(sleeping).as("actual server query started").isTrue();pending.cancel(true);
                long releaseDeadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(7);
                while(System.nanoTime()<releaseDeadline && metrics.find("libseat.analytics.duration").tag("operation","filters").timers().stream().mapToLong(io.micrometer.core.instrument.Timer::count).sum()!=1)java.util.concurrent.locks.LockSupport.parkNanos(10_000_000);
                assertThat(metrics.get("libseat.analytics.inflight").gauge().value()).isZero();
                assertThat(f.reader.getHikariPoolMXBean().getActiveConnections()).isZero();
                assertThat(metrics.find("libseat.analytics.stage.duration").tag("stage","sql").tag("outcome","failure").timers().stream().mapToLong(io.micrometer.core.instrument.Timer::count).sum()).isEqualTo(1);
                assertThat(metrics.find("libseat.analytics.stage.duration").tag("stage","hold").timers().stream().mapToLong(io.micrometer.core.instrument.Timer::count).sum()).isEqualTo(1);
                assertThat(metrics.find("libseat.analytics.duration").tag("operation","filters").timers().stream().mapToLong(io.micrometer.core.instrument.Timer::count).sum()).isEqualTo(1);
            } finally {pending.cancel(true);}
        } finally {
            f.writer.execute("drop policy phase7_slow_library on libraries");f.writer.execute("alter table libraries disable row level security");f.writer.execute("drop function phase7_slow_library()");
        }
        assertThat(service.filters(f.owner).libraries()).hasSize(1);
    }
    @Test void actualServerStatementTimeoutRetainsSqlStateAndReleasesResources()throws Exception {
        f.load(sample("cross_hour"));var metrics=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();var failures=new ArrayList<OnlineAnalyticsDiagnostics.Failure>();
        var observed=new OnlineAnalyticsDataSource(f.reader);
        var service=new OnlineAnalyticsService(observed,new org.springframework.jdbc.datasource.DataSourceTransactionManager(observed),Clock.systemUTC(),id->{},metrics,20,new OnlineAnalyticsDiagnostics(metrics,failures::add));
        f.writer.execute("create function diagnostics_slow_library() returns boolean language plpgsql as $$ begin perform pg_sleep(10); return true; end $$");
        f.writer.execute("alter table libraries enable row level security");f.writer.execute("create policy diagnostics_slow_library on libraries using(diagnostics_slow_library())");
        try {
            assertThatThrownBy(()->service.filters(f.owner)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo("ANALYTICS_TIMEOUT"));
            assertThat(failures).singleElement().satisfies(failure->{assertThat(failure.stage()).isEqualTo("sql");assertThat(failure.causes()).anyMatch(c->"57014".equals(c.sqlState()));assertThat(failure.timings()).containsKeys("sql","hold");});
            assertThat(f.reader.getHikariPoolMXBean().getActiveConnections()).isZero();assertThat(metrics.get("libseat.analytics.inflight").gauge().value()).isZero();assertThat(OnlineAnalyticsDiagnostics.current()).isNull();
        } finally {f.writer.execute("drop policy diagnostics_slow_library on libraries");f.writer.execute("alter table libraries disable row level security");f.writer.execute("drop function diagnostics_slow_library()");}
        assertThat(service.filters(f.owner).libraries()).hasSize(1);
    }
    @Test void nanosecondCutoffCannotRoundAcrossAnIntegerSecondInPostgres() throws Exception {
        var c=sample("cross_hour");f.load(c);
        f.writer.execute("update reservations set status='CHECKED_IN',start_time='10:00',end_time='10:01',checkin_at='2026-11-19T10:00:00+08:00',completed_at=null");
        var result=f.service(Instant.parse("2026-11-19T02:00:00.999999900Z")).dashboard(f.owner,OnlineFixture.query(c),true);
        assertThat(result.metadata().asOf()).isEqualTo(Instant.parse("2026-11-19T02:00:00.999999Z"));
        assertThat(result.period().summary().usageSeconds()).isZero();
        assertThat(result.hours().stream().mapToLong(Hour::usageSeconds).sum()).isZero();
    }
}
