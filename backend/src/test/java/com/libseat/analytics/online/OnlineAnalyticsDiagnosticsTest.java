package com.libseat.analytics.online;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.libseat.exception.BusinessException;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionTimedOutException;
import tools.jackson.databind.ObjectMapper;

class OnlineAnalyticsDiagnosticsTest {
    final SimpleMeterRegistry meters=new SimpleMeterRegistry();
    final List<OnlineAnalyticsDiagnostics.Failure> failures=new CopyOnWriteArrayList<>();
    final OnlineAnalyticsDiagnostics diagnostics=new OnlineAnalyticsDiagnostics(meters,failures::add);
    HikariDataSource pool()throws Exception {var pool=mock(HikariDataSource.class);when(pool.getMetricRegistry()).thenReturn(meters);return pool;}
    OnlineAnalyticsService service(DataSource pool){var observed=new OnlineAnalyticsDataSource(pool);return new OnlineAnalyticsService(observed,new DataSourceTransactionManager(observed),Clock.systemUTC(),id->{},meters,20,diagnostics);}
    void failsAs(OnlineAnalyticsService service,String reason){
        assertThatThrownBy(()->service.filters(UUID.randomUUID())).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getReason()).isEqualTo(reason));
        assertThat(OnlineAnalyticsDiagnostics.current()).isNull();assertThat(meters.get("libseat.analytics.inflight").gauge().value()).isZero();
    }
    @Test void poolWaitTimeoutRemainsBusyWhenPoolStateChangesBeforeHandling()throws Exception {
        for(int active:List.of(0,2)){
            var pool=pool();var mx=mock(com.zaxxer.hikari.HikariPoolMXBean.class);
            when(mx.getActiveConnections()).thenReturn(active);when(pool.getHikariPoolMXBean()).thenReturn(mx);
            when(pool.getConnection()).thenThrow(new SQLTransientConnectionException("pool timeout with secret"));
            failsAs(service(pool),"ANALYTICS_BUSY");verify(pool,never()).getHikariPoolMXBean();
        }
        assertThat(failures).allSatisfy(f->{assertThat(f.stage()).isEqualTo("acquire");assertThat(f.timings()).containsKey("acquire").doesNotContainKey("hold");});
    }
    @Test void realConnectionAuthUnknownAndNextExceptionFaultsNeverBecomeBusyEvenWithFullPool()throws Exception {
        var connection=new SQLTransientConnectionException("secret","08006",1,new SQLException("password=secret","08006"));
        var auth=new SQLTransientConnectionException("secret","28P01",1,new SQLException("secret","28P01"));
        var next=new SQLTransientConnectionException("secret");next.setNextException(new SQLException("secret","08001"));
        for(var error:List.of(connection,auth,next,new SQLException("unknown secret"))){
            var pool=pool();when(pool.getConnection()).thenThrow(error);failsAs(service(pool),"ANALYTICS_UNAVAILABLE");verify(pool,never()).getHikariPoolMXBean();
        }
    }
    @Test void aTransientExceptionFromAnUnrecognisedDataSourceIsNotEvidenceOfPoolSaturation()throws Exception {
        var raw=mock(DataSource.class);when(raw.getConnection()).thenThrow(new SQLTransientConnectionException("unknown"));failsAs(service(raw),"ANALYTICS_UNAVAILABLE");
    }
    Connection connected(HikariDataSource pool)throws Exception {
        var c=mock(Connection.class);when(c.getAutoCommit()).thenReturn(true);when(pool.getConnection()).thenReturn(c);return c;
    }
    @Test void sqlRuntimeFailureIsUnavailableAndResourcesAndStageTimersSurviveRollback()throws Exception {
        var pool=pool();var c=connected(pool);var statement=mock(Statement.class);when(c.createStatement()).thenReturn(statement);
        when(statement.execute(anyString())).thenThrow(new IllegalStateException("secret SQL"));
        failsAs(service(pool),"ANALYTICS_UNAVAILABLE");verify(c).rollback();verify(c).close();
        var f=failures.getFirst();assertThat(f.stage()).isEqualTo("sql");assertThat(f.timings()).containsKeys("acquire","hold","sql");
        assertThat(meters.find("libseat.analytics.stage.duration").tag("stage","hold").timers().stream().mapToLong(t->t.count()).sum()).isEqualTo(1);
        verify(pool,never()).getHikariPoolMXBean();
    }
    @Test void sqlCancelAndNestedTransactionDeadlineRemainTimeouts()throws Exception {
        var pool=pool();var c=connected(pool);var statement=mock(Statement.class);when(c.createStatement()).thenReturn(statement);
        when(statement.execute(anyString())).thenThrow(new SQLException("secret SQL","57014"));failsAs(service(pool),"ANALYTICS_TIMEOUT");
        try(var scope=diagnostics.begin("dashboard")){
            assertThat(OnlineAnalyticsDiagnostics.reason(new RuntimeException(new TransactionTimedOutException("secret")),scope)).isEqualTo("ANALYTICS_TIMEOUT");
        }
    }
    @Test void rollbackFailureCannotHideTheOriginalStatementTimeout(){
        var error=new org.springframework.transaction.TransactionSystemException("secret rollback",new SQLException("secret","25P02"));
        error.initApplicationException(new SQLException("secret original","57014"));
        try(var scope=diagnostics.begin("dashboard")){
            assertThat(OnlineAnalyticsDiagnostics.reason(error,scope)).isEqualTo("ANALYTICS_TIMEOUT");
            assertThat(scope.failure("ANALYTICS_TIMEOUT",error).causes()).anyMatch(c->"57014".equals(c.sqlState()));
        }
    }
    @Test void failedAcquisitionCannotMisclassifyAnUnrelatedLaterFailure()throws Exception {
        var pool=pool();when(pool.getConnection()).thenThrow(new SQLTransientConnectionException("secret"));var observed=new OnlineAnalyticsDataSource(pool);
        try(var scope=diagnostics.begin("dashboard")){
            assertThatThrownBy(observed::getConnection).isInstanceOf(SQLException.class);
            assertThat(OnlineAnalyticsDiagnostics.reason(new IllegalStateException("later"),scope)).isEqualTo("ANALYTICS_UNAVAILABLE");
        }
    }
    @Test void jdbcProxiesPreserveExceptionIdentityConnectionIdentityAndOneClose()throws Exception {
        var raw=mock(DataSource.class);var c=mock(Connection.class);var s=mock(PreparedStatement.class);var error=new SQLException("secret SQL","42601");
        when(raw.getConnection()).thenReturn(c);when(c.prepareStatement(anyString())).thenReturn(s);when(s.executeQuery()).thenThrow(error);
        try(var scope=diagnostics.begin("dashboard")){
            var connection=new OnlineAnalyticsDataSource(raw).getConnection();var statement=connection.prepareStatement("SELECT secret");
            assertThat(statement.getConnection()).isSameAs(connection);assertThat(connection.unwrap(Connection.class)).isSameAs(connection);
            assertThatThrownBy(statement::executeQuery).isSameAs(error);connection.close();connection.close();verify(c).close();
            assertThat(scope.timings.get(OnlineAnalyticsDiagnostics.Stage.HOLD)[0]).isEqualTo(1);
        }
        assertThat(OnlineAnalyticsDiagnostics.current()).isNull();
    }
    @Test void closeFailureIsTimedAndContextIsClearedWithoutReplacingTheSqlException()throws Exception {
        var raw=mock(DataSource.class);var c=mock(Connection.class);var error=new SQLException("secret close","08006");
        when(raw.getConnection()).thenReturn(c);doThrow(error).when(c).close();
        try(var scope=diagnostics.begin("dashboard")){
            var connection=new OnlineAnalyticsDataSource(raw).getConnection();assertThatThrownBy(connection::close).isSameAs(error);
            assertThat(scope.failedStage).isEqualTo(OnlineAnalyticsDiagnostics.Stage.HOLD);
            assertThat(meters.get("libseat.analytics.stage.duration").tags("stage","hold","outcome","failure").timer().count()).isEqualTo(1);
        }
        assertThat(OnlineAnalyticsDiagnostics.current()).isNull();
    }
    @Test void connectionsRecordTheirBorrowingScopeWhenClosedInsideANestedScope()throws Exception {
        var raw=mock(DataSource.class);when(raw.getConnection()).thenAnswer(call->mock(Connection.class));var observed=new OnlineAnalyticsDataSource(raw);
        try(var parent=diagnostics.begin("filters")){
            var outer=observed.getConnection();try(var child=diagnostics.begin("dashboard")){
                var inner=observed.getConnection();outer.close();inner.close();
                assertThat(parent.timings.get(OnlineAnalyticsDiagnostics.Stage.HOLD)[0]).isEqualTo(1);
                assertThat(child.timings.get(OnlineAnalyticsDiagnostics.Stage.HOLD)[0]).isEqualTo(1);
            }
        }
        assertThat(OnlineAnalyticsDiagnostics.current()).isNull();
    }
    @Test void nestedScopesAndVirtualThreadsRestoreTheirOwnContexts()throws Exception {
        try(var parent=diagnostics.begin("filters")){
            try(var child=diagnostics.begin("dashboard")){assertThat(OnlineAnalyticsDiagnostics.current()).isSameAs(child);}
            assertThat(OnlineAnalyticsDiagnostics.current()).isSameAs(parent);
            try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
                var jobs=new ArrayList<Future<?>>();for(int i=0;i<12;i++)jobs.add(executor.submit(()->{
                    assertThat(OnlineAnalyticsDiagnostics.current()).isNull();try(var child=diagnostics.begin("dashboard")){assertThat(OnlineAnalyticsDiagnostics.current()).isSameAs(child);}assertThat(OnlineAnalyticsDiagnostics.current()).isNull();
                }));for(var job:jobs)job.get(5,TimeUnit.SECONDS);
            }
            assertThat(OnlineAnalyticsDiagnostics.current()).isSameAs(parent);
        }
        assertThat(OnlineAnalyticsDiagnostics.current()).isNull();
    }
    @Test void diagnosticsAreBoundedAndExcludeMessagesSqlCredentialsAndStackFileNames(){
        var outer=new SQLException("SELECT secret password=credential","08006",17);var inner=new SQLException("jdbc://private","bad-secret-state",3);outer.initCause(inner);inner.initCause(outer);
        outer.setStackTrace(new StackTraceElement[]{new StackTraceElement("SafeClass","safeMethod","private-secret.sql",20)});
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(OnlineAnalyticsDiagnostics.class);
        var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();appender.start();logger.addAppender(appender);
        try(var scope=diagnostics.begin("dashboard")){
            var f=scope.failure("ANALYTICS_UNAVAILABLE",outer);var text=new ObjectMapper().writeValueAsString(f);
            assertThat(text).doesNotContain("secret","credential","jdbc://private").contains("08006","SafeClass");assertThat(f.causes()).hasSize(2);
            assertThat(appender.list).allSatisfy(event->assertThat(event.getFormattedMessage()).doesNotContain("secret","credential","jdbc://private"));
        }finally{logger.detachAppender(appender);appender.stop();}
    }
    @Test void optionalObserverFailureDoesNotReplaceTheOriginalRequestFailure(){
        var broken=new OnlineAnalyticsDiagnostics(meters,f->{throw new IllegalStateException("secret observer");});
        try(var scope=broken.begin("dashboard")){assertThatCode(()->scope.failure("ANALYTICS_UNAVAILABLE",new IllegalStateException("secret request"))).doesNotThrowAnyException();}
        assertThat(OnlineAnalyticsDiagnostics.current()).isNull();
    }
}
