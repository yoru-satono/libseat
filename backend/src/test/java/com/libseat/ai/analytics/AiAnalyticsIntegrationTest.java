package com.libseat.ai.analytics;

import com.libseat.ai.AiQueryResult;
import com.libseat.exception.BusinessException;
import com.libseat.service.AnalyticsService;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import static com.libseat.ai.analytics.AiAnalyticsTools.*;
import static com.libseat.ai.analytics.AiAnalyticsFixture.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AiAnalyticsIntegrationTest {
    AiAnalyticsFixture fixture;AnalyticsService analytics;AiAnalyticsTools tools;AiAnalyticsAccess access;
    final UUID owner=UUID.randomUUID();final LocalDate from=LocalDate.of(2026,11,3),to=from.plusDays(1);
    @BeforeAll void start(){
        fixture=new AiAnalyticsFixture();var beans=new DefaultListableBeanFactory();
        beans.registerSingleton("warehouse",fixture.reader);beans.registerSingleton("manager",new DataSourceTransactionManager(fixture.reader));
        analytics=new AnalyticsService(beans.getBeanProvider(javax.sql.DataSource.class),beans.getBeanProvider(org.springframework.transaction.PlatformTransactionManager.class));
        access=mock(AiAnalyticsAccess.class);tools=new AiAnalyticsTools(analytics,access,Clock.fixed(Instant.parse("2026-11-05T02:00:00Z"),ZoneId.of("Asia/Shanghai")));
    }
    @BeforeEach void setup(){fixture.reset();reset(access);}
    @AfterAll void close(){fixture.close();}
    record Sample(String question,Metric metric,UUID library,String expected){}
    Stream<Sample> twentyFiveQuestions(){
        var out=new ArrayList<Sample>();var expected=List.of(List.of("24","0.83333333","0.16666667","70.00000000","0.50000000"),
                List.of("4","0.50000000","0.50000000","10.00000000","0.25000000"),List.of("20","0.90000000","0.10000000","60.00000000","0.75000000"));
        var labels=List.of("全部馆","甲馆0层安静区","乙馆负一层讨论区");
        for(int scope=0;scope<3;scope++)for(var metric:Metric.values())out.add(new Sample("11月3至4日"+labels.get(scope)+"的"+metric,metric,scope==0?null:scope==1?A:B,expected.get(scope).get(metric.ordinal())));
        for(var metric:Metric.values()){
            out.add(new Sample("11月3至4日的"+metric+"比上一等长周期如何",metric,null,expected.getFirst().get(metric.ordinal())));
            out.add(new Sample("11月3至4日各馆"+metric+"排名并比较前期",metric,null,expected.getFirst().get(metric.ordinal())));
        }
        return out.stream();
    }
    @ParameterizedTest(name="{0}") @MethodSource("twentyFiveQuestions")
    void frozenQuestionsMatchGoldenArithmetic(Sample sample){
        boolean compare=sample.question().contains("周期") || sample.question().contains("前期"),ranking=sample.question().contains("排名");
        var result=compare?tools.compare(owner,new Comparison(from,to,null,null,sample.library(),null,null,sample.metric(),ranking?Group.LIBRARY:Group.TOTAL,null))
                :tools.query(owner,new Query(from,to,sample.library(),sample.library()==A?Integer.valueOf(0):sample.library()==B?Integer.valueOf(-1):null,sample.library()==A?"QUIET":sample.library()==B?"DISCUSSION":null,sample.metric(),null,null));
        assertThat(decimal(summary(result).get(sample.metric().key))).isEqualByComparingTo(sample.expected());
        assertThat(result.get("comparable")).isEqualTo(true);verify(access,times(2)).requireAdmin(owner);
        if(ranking){assertThat((List<?>)result.get("ranking")).isNotEmpty();assertThat(result.get("previous")).isNotNull();}
    }
    @Test void ratesAreWeightedAndPercentagePointsDifferFromRelativeChange(){
        var result=tools.compare(owner,new Comparison(from,to,null,null,A,null,null,Metric.NO_SHOW_RATE,null,null));
        var change=(Map<?,?>)result.get("change");assertThat(decimal(change.get("percentagePoints"))).isEqualByComparingTo("40");
        assertThat(decimal(change.get("relativeChange"))).isEqualByComparingTo("4");
        assertThat(summary(tools.query(owner,new Query(from,to,null,null,null,Metric.NO_SHOW_RATE,null,null))).get("noShowDenominator")).isEqualTo(24L);
        var answer=AiAnalyticsAnswer.render(List.of(new AiQueryResult(UUID.randomUUID(),"comparePeriods",Map.of(),OffsetDateTime.now(),result)));
        assertThat(answer).contains("40 个百分点","400%","2026-11-05T00:00:00Z").doesNotContain("Asia/Shanghai");
    }
    @Test void missingDaysSuppressDifferenceAndRankingEvenWhenStaleFactsExist(){
        fixture.writer.update("delete from meta.analytics_partitions where business_date=?",from);
        var result=tools.compare(owner,new Comparison(from,to,null,null,null,null,null,Metric.NO_SHOW_RATE,Group.LIBRARY,null));
        assertThat(result.get("comparable")).isEqualTo(false);assertThat(result.get("change")).isNull();assertThat((List<?>)result.get("ranking")).isEmpty();
        assertThat(summary(result).get("rootReservationCount")).isEqualTo(12L);
    }
    @Test void emptyPublishedZeroAndZeroDenominatorsRemainDistinct(){
        var zero=tools.query(owner,new Query(from,to,ZERO,null,null,Metric.NO_SHOW_RATE,null,null));
        assertThat(summary(zero).get("rootReservationCount")).isEqualTo(0L);assertThat(summary(zero).get("noShowRate")).isNull();
        var none=tools.query(owner,new Query(from.minusYears(1),to.minusYears(1),null,null,null,null,null,null));
        assertThat(((Map<?,?>)none.get("current")).get("summary")).isNull();
        var change=change(Map.of("rootReservationCount",1),Map.of("rootReservationCount",0),Metric.ROOT_RESERVATIONS);
        assertThat(change).containsEntry("reasonCode", "ZERO_BASELINE");
        assertThat(change.get("relativeChange")).isNull();assertThat(decimal(change.get("delta"))).isEqualByComparingTo("1");
    }
    @Test void tiesHaveStableCompetitionRanksAndNullRatiosAreExcluded(){
        fixture.writer.update("update dws.library_day set checked_root_count=1,no_show_root_count=1 where library_id=? and business_date>=?",B,from);
        var result=tools.query(owner,new Query(from,to,null,null,null,Metric.NO_SHOW_RATE,Group.LIBRARY,null));
        var rows=(List<Map<String,Object>>)result.get("ranking");assertThat(rows).hasSize(2);assertThat(rows).allSatisfy(r -> assertThat(r.get("rank")).isEqualTo(1));
        assertThat(result.get("excludedLibraries")).isEqualTo(1);
        assertThat(AiAnalyticsAnswer.render(List.of(new AiQueryResult(UUID.randomUUID(),"queryMetrics",Map.of(),OffsetDateTime.now(),result))))
                .contains("比例分母为零","排除 1 家").doesNotContain("缺少发布");
    }
    @Test void defaultsUseNaturalDatesAndWarningsRetainPublicationEvidence(){
        fixture.writer.update("update meta.analytics_partitions set quality_status='WARN' where business_date=?",from);
        var result=tools.publication(owner,new Publication(null,null));var period=(Map<?,?>)result.get("current");
        assertThat(period.get("dateFrom")).isEqualTo("2026-10-29");assertThat(period.get("dateTo")).isEqualTo("2026-11-04");
        assertThat(period.get("quality")).isEqualTo("WARN");assertThat((List<?>)period.get("partitions")).hasSize(4);
    }
    @Test void badInputsAndUnknownLibrariesAreRejected(){
        for(Query q:List.of(new Query(from,null,null,null,null,null,null,null),new Query(from,to,null,32768,null,null,null,null),new Query(from,to,null,null,"SQL",null,null,null),new Query(from,from.plusDays(366),null,null,null,null,null,null),new Query(to,from,null,null,null,null,null,null)))
            assertThatThrownBy(() -> tools.query(owner,q)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> tools.query(owner,new Query(from,to,UUID.randomUUID(),null,null,null,null,null))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> tools.compare(owner,new Comparison(from,to,from.minusDays(1),from.minusDays(1),null,null,null,null,null,null))).isInstanceOf(BusinessException.class);
    }
    @Test void filtersAndReadOnlyRoleUsePublishedWarehouseIdentity(){
        assertThat((List<?>)tools.filters(owner,new Filters("甲",1)).get("items")).hasSize(1);
        var read=new org.springframework.jdbc.core.JdbcTemplate(fixture.reader);
        assertThatThrownBy(() -> read.update("delete from dws.library_day")).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    @Test void snapshotIsStableAcrossConcurrentPublicationCommit()throws Exception{
        var ready=new CountDownLatch(1);var changed=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var future=executor.submit(() -> analytics.readSnapshot(jdbc -> {long before=jdbc.queryForObject("select sum(root_reservation_count) from dws.library_day",Long.class);ready.countDown();
                try{if(!changed.await(5,TimeUnit.SECONDS))throw new AssertionError("writer did not finish");}catch(InterruptedException e){throw new RuntimeException(e);}
                return new HashMap<>(Map.of("before",before,"after",jdbc.queryForObject("select sum(root_reservation_count) from dws.library_day",Long.class)));}));
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();fixture.writer.update("update dws.library_day set root_reservation_count=999");changed.countDown();
            var result=future.get(5,TimeUnit.SECONDS);assertThat(result.get("before")).isEqualTo(result.get("after"));
        }
    }
    @Test void revocationBeforeAndAfterWarehouseReadNeverReturnsFacts(){
        doThrow(new BusinessException(com.libseat.common.ErrorCode.FORBIDDEN)).when(access).requireAdmin(owner);
        assertThatThrownBy(() -> tools.publication(owner,new Publication(from,to))).isInstanceOf(BusinessException.class);
        reset(access);doNothing().doThrow(new BusinessException(com.libseat.common.ErrorCode.FORBIDDEN)).when(access).requireAdmin(owner);
        assertThatThrownBy(() -> tools.publication(owner,new Publication(from,to))).isInstanceOf(BusinessException.class);
    }
    @Test void fullYearResultFitsEventBudgetAndModelProjectionIsCompact(){
        fixture.writer.execute("truncate meta.analytics_partitions");
        for(int i=-366;i<366;i++)fixture.writer.update("insert into meta.analytics_partitions values(?,?,?,'2026-11-05T00:00:00Z','PASS','2026-11-05T01:00:00Z')",from.plusDays(i),UUID.randomUUID(),UUID.randomUUID());
        var result=tools.compare(owner,new Comparison(from,from.plusDays(365),from.minusDays(366),from.minusDays(1),null,null,null,null,null,null));
        var full=new com.libseat.ai.AiQueryResult(UUID.randomUUID(),"comparePeriods",Map.of(),OffsetDateTime.now(),result);
        var json=new tools.jackson.databind.ObjectMapper();assertThat(json.writeValueAsString(full).length()).isLessThan(524288);
        assertThat(json.writeValueAsString(forModel(full))).doesNotContain("\"daily\"","\"partitions\"").hasSizeLessThan(10000);
    }
    Map<String,Object> summary(Map<String,Object> result){return (Map<String,Object>)((Map<?,?>)result.get("current")).get("summary");}
    BigDecimal decimal(Object value){return new BigDecimal(value.toString());}
}
