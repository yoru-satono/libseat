package com.libseat.ai.report;

import com.libseat.ai.*;
import com.libseat.ai.analytics.*;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import com.libseat.service.AnalyticsService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.PostgreSQLContainer;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.libseat.ai.analytics.AiAnalyticsFixture.*;
import static com.libseat.ai.report.ReportFixture.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AiReportIntegrationTest {
    final PostgreSQLContainer<?> business=new PostgreSQLContainer<>("postgres:17-alpine").withCreateContainerCmdModifier(c -> c.withName("libseat-test-ai5-business-"+UUID.randomUUID().toString().substring(0,8))).withInitScript("db/init/01_schema.sql");
    AiAnalyticsFixture warehouse;JdbcTemplate jdbc;AiAnalyticsTools tools;AiAnalyticsAccess access;AiProperties properties;AiRequestLimiter limiter;AiReportService reports;AiReportWriter writer;
    final ObjectMapper json=new ObjectMapper();UUID owner,other;
    DefaultListableBeanFactory modelBeans;
    @BeforeAll void start(){
        business.start();warehouse=new AiAnalyticsFixture();jdbc=new JdbcTemplate(new DriverManagerDataSource(business.getJdbcUrl(),business.getUsername(),business.getPassword()));
        var source=new DefaultListableBeanFactory();source.registerSingleton("warehouse",warehouse.reader);source.registerSingleton("manager",new DataSourceTransactionManager(warehouse.reader));
        var analytics=new AnalyticsService(source.getBeanProvider(javax.sql.DataSource.class),source.getBeanProvider(PlatformTransactionManager.class));
        access=new AiAnalyticsAccess(jdbc,CLOCK);tools=new AiAnalyticsTools(analytics,access,CLOCK);
        modelBeans=new DefaultListableBeanFactory();var model=mock(ChatModel.class);when(model.getOptions()).thenReturn(ChatOptions.builder().model("fixture-model").build());modelBeans.registerSingleton("model",model);
    }
    @BeforeEach void resetData(){
        publish(warehouse);jdbc.update("delete from ai_reports");jdbc.update("delete from users");owner=admin("owner");other=admin("other");
        properties=new AiProperties();properties.setApiKey("fixture");limiter=new AiRequestLimiter(properties);writer=mock(AiReportWriter.class);
        when(writer.write(any(),any())).thenAnswer(call -> {var d=(ReportContent.Document)call.getArgument(0);return new AiReportWriter.Result(new ReportContent.Selection(List.of("F01","M01"),d.facts().stream().anyMatch(f -> f.id().equals("D01"))?List.of("D01"):List.of(),List.of("REVIEW_DATA_QUALITY")),"fixture-model",100,20);});
        reports=service();
    }
    AiReportService service(){return new AiReportService(jdbc,access,tools,limiter,writer,properties,modelBeans.getBeanProvider(ChatModel.class),new SimpleMeterRegistry(),CLOCK,true);}
    @AfterEach void closeService(){reports.close();}
    @AfterAll void close(){warehouse.close();business.close();}
    UUID admin(String name){UUID id=UUID.randomUUID();jdbc.update("insert into users(user_id,user_no,real_name,password_hash,email,role,status) values(?,?,?,'fixture',?,'ADMIN','ACTIVE')",id,name,name,name+"@example.test");return id;}
    AiReportView.Request query(){return new AiReportView.Request(UUID.randomUUID(),WEEK,null,null,null);}
    AiReportView await(UUID id)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);AiReportView view;do{view=reports.get(owner,id);if(!view.status().equals("GENERATING"))return view;Thread.sleep(15);}while(System.nanoTime()<end);throw new AssertionError("Report did not terminate");}
    ReportContent.Document document(UUID library,Integer floor,String area){return ReportContent.build(json.valueToTree(tools.report(owner,WEEK,library,floor,area)));}
    enum Evaluation { TOTAL_ROOTS, A_ROOTS, B_ROOTS, WEIGHTED_RATE, PERCENTAGE_POINTS, RELATIVE_CHANGE, USAGE_MINUTES, WAITLIST_RATE,
        FLOOR_ZERO, NEGATIVE_FLOOR, AREA_FILTER, EMPTY_PUBLISHED, ZERO_BASELINE, MISSING_CURRENT, MISSING_PREVIOUS, NONE_PUBLISHED,
        STALE_FACTS, QUALITY_WARN, DAILY_VALUES, BATCH_EVIDENCE }
    @ParameterizedTest(name="AI5 frozen evaluation: {0}") @EnumSource(Evaluation.class)
    void twentyFrozenReportScenarios(Evaluation sample){
        switch(sample){
            case TOTAL_ROOTS -> assertThat(document(null,null,null).metrics().get(0).current()).isEqualTo("84");
            case A_ROOTS -> assertThat(document(A,null,null).metrics().get(0).current()).isEqualTo("14");
            case B_ROOTS -> assertThat(document(B,null,null).metrics().get(0).current()).isEqualTo("70");
            case WEIGHTED_RATE -> assertThat(document(null,null,null).metrics().get(2).current()).isEqualTo("16.67%");
            case PERCENTAGE_POINTS -> assertThat(document(A,null,null).metrics().get(2).change()).contains("+40 个百分点");
            case RELATIVE_CHANGE -> assertThat(document(A,null,null).metrics().get(2).change()).contains("+400%");
            case USAGE_MINUTES -> assertThat(document(null,null,null).metrics().get(3).current()).isEqualTo("245 分钟");
            case WAITLIST_RATE -> assertThat(document(A,null,null).metrics().get(4).current()).isEqualTo("25%");
            case FLOOR_ZERO -> assertThat(document(null,0,null).metrics().get(0).current()).isEqualTo("14");
            case NEGATIVE_FLOOR -> assertThat(document(null,-1,null).metrics().get(0).current()).isEqualTo("70");
            case AREA_FILTER -> assertThat(document(null,null,"QUIET").metrics().get(0).current()).isEqualTo("14");
            case EMPTY_PUBLISHED -> {var d=document(ZERO,null,null);assertThat(d.metrics().get(0).current()).isEqualTo("0");assertThat(d.metrics().get(2).current()).isEqualTo("暂无可判定数据");}
            case ZERO_BASELINE -> {warehouse.writer.update("delete from dws.library_day where business_date<?",WEEK);assertThat(document(A,null,null).metrics().get(0).change()).contains("前期为零");}
            case MISSING_CURRENT -> {warehouse.writer.update("delete from meta.analytics_partitions where business_date=?",WEEK);var d=document(null,null,null);assertThat(d.evidence().path("comparable").asBoolean()).isFalse();assertThat(d.metrics().get(0).change()).contains("暂不比较");}
            case MISSING_PREVIOUS -> {warehouse.writer.update("delete from meta.analytics_partitions where business_date=?",WEEK.minusDays(1));assertThat(document(null,null,null).facts()).noneMatch(f -> f.id().startsWith("D"));}
            case NONE_PUBLISHED -> {warehouse.writer.execute("truncate meta.analytics_partitions");assertThat(document(null,null,null).metrics()).allMatch(m -> m.current().equals("未发布") && m.previous().equals("未发布"));}
            case STALE_FACTS -> {warehouse.writer.update("delete from meta.analytics_partitions where business_date=?",WEEK);assertThat(document(null,null,null).metrics().get(0).current()).isEqualTo("72");}
            case QUALITY_WARN -> {warehouse.writer.update("update meta.analytics_partitions set quality_status='WARN' where business_date=?",WEEK);assertThat(document(null,null,null).allowedSuggestions()).contains("CHECK_PUBLICATION");}
            case DAILY_VALUES -> {var d=document(A,null,null);assertThat(d.trends().get(0).current()).hasSize(7).allMatch(p -> p.value()==2d);assertThat(d.trends().get(1).current()).allMatch(p -> p.value()==50d);}
            case BATCH_EVIDENCE -> {var d=document(null,null,null);assertThat(d.evidence().path("current").path("partitions").size()).isEqualTo(7);assertThat(d.evidence().path("previous").path("partitions").size()).isEqualTo(7);}
        }
    }
    @Test void persistedSnapshotIdempotencyOwnershipAndReadWithAiOff()throws Exception{
        var q=query();var created=reports.create(owner,q);var ready=await(created.id());assertThat(ready.status()).isEqualTo("READY");
        assertThat(reports.create(owner,q).id()).isEqualTo(ready.id());verify(writer,times(1)).write(any(),any());
        assertThatThrownBy(() -> reports.create(owner,new AiReportView.Request(q.requestId(),WEEK,A,null,null))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> reports.get(other,ready.id())).isInstanceOf(BusinessException.class);assertThat(reports.list(other,1,20).items()).isEmpty();
        assertThat(reports.list(owner,1,20).items().getFirst().document()).isNull();
        warehouse.writer.execute("truncate meta.analytics_partitions,dws.library_day");properties.setEnabled(false);
        assertThat(reports.get(owner,ready.id()).document()).isEqualTo(ready.document());var bytes=new AiReportPdf().render(reports.get(owner,ready.id()));assertThat(bytes).hasSizeGreaterThan(1000);
        jdbc.update("update users set role='STUDENT' where user_id=?",owner);assertThatThrownBy(() -> reports.get(owner,ready.id())).isInstanceOf(BusinessException.class);
    }
    @Test void generationDowngradeFailsAndSharedChatBudgetIsReleased()throws Exception{
        var entered=new CountDownLatch(1);var finish=new CountDownLatch(1);
        properties.setMaxConcurrent(1);
        doAnswer(call -> {entered.countDown();finish.await(3,TimeUnit.SECONDS);return new AiReportWriter.Result(new ReportContent.Selection(List.of("F01"),List.of(),List.of("REVIEW_DATA_QUALITY")),"fixture",1,1);}).when(writer).write(any(),any());
        var q=query();var id=reports.create(owner,q).id();assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
        assertThat(reports.create(owner,q).id()).isEqualTo(id);
        var conversations=new AiConversations(properties,CLOCK,limiter);var chat=conversations.create(owner).id();assertThatThrownBy(() -> conversations.begin(owner,chat,"hello")).isInstanceOf(BusinessException.class);
        var otherChat=conversations.create(other).id();assertThatThrownBy(() -> conversations.begin(other,otherChat,"hello")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> reports.delete(owner,id)).isInstanceOf(BusinessException.class);
        jdbc.update("update users set role='STUDENT' where user_id=?",owner);finish.countDown();
        for(int i=0;i<200 && jdbc.queryForObject("select status from ai_reports where report_id=?",String.class,id).equals("GENERATING");i++)Thread.sleep(15);
        assertThat(jdbc.queryForObject("select status from ai_reports where report_id=?",String.class,id)).isEqualTo("FAILED");
        jdbc.update("update users set role='ADMIN' where user_id=?",owner);var lease=conversations.begin(owner,chat,"new");lease.cancel();
    }
    @Test void invalidOutputAndModelFaultNeverProduceSuccessAndRetryCreatesANewRecord()throws Exception{
        doThrow(new IllegalArgumentException("unsafe model payload")).when(writer).write(any(),any());var first=await(reports.create(owner,query()).id());
        assertThat(first.status()).isEqualTo("FAILED");assertThat(first.failureCode()).isEqualTo("INVALID_OUTPUT");assertThat(first.failureMessage()).doesNotContain("unsafe");
        assertThatThrownBy(() -> new AiReportPdf().render(first)).isInstanceOf(BusinessException.class);
        doThrow(new IllegalStateException("private SDK error")).when(writer).write(any(),any());var second=await(reports.create(owner,query()).id());assertThat(second.status()).isEqualTo("FAILED");assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.failureMessage()).doesNotContain("private");reports.delete(owner,first.id());assertThatThrownBy(() -> reports.get(owner,first.id())).isInstanceOf(BusinessException.class);
    }
    @Test void timeoutAndRestartRecoveryTerminateWithoutAutomaticModelRetries()throws Exception{
        properties.setTimeout(Duration.ofMillis(500));doAnswer(call -> {Thread.sleep(600);return new AiReportWriter.Result(new ReportContent.Selection(List.of("F01"),List.of(),List.of("REVIEW_DATA_QUALITY")),"fixture",1,1);}).when(writer).write(any(),any());
        var timed=await(reports.create(owner,query()).id());assertThat(timed.status()).isEqualTo("FAILED");assertThat(timed.failureCode()).isEqualTo("TIMEOUT");
        jdbc.update("update ai_reports set status='GENERATING',completed_at=null where report_id=?",timed.id());reports.recover();assertThat(reports.get(owner,timed.id()).failureCode()).isEqualTo("INTERRUPTED");verify(writer,times(1)).write(any(),any());
    }
    @Test void sameSnapshotSurvivesConcurrentPublicationSwitch()throws Exception{
        var source=new DefaultListableBeanFactory();source.registerSingleton("warehouse",warehouse.reader);source.registerSingleton("manager",new DataSourceTransactionManager(warehouse.reader));
        var switched=new AtomicBoolean();
        var real=new AnalyticsService(source.getBeanProvider(javax.sql.DataSource.class),source.getBeanProvider(PlatformTransactionManager.class));
        var intercepted=new AnalyticsService(source.getBeanProvider(javax.sql.DataSource.class),source.getBeanProvider(PlatformTransactionManager.class)){
            @Override public Map<String,Object> readSnapshot(java.util.function.Function<JdbcTemplate,Map<String,Object>> action){return real.readSnapshot(snapshot -> {
                snapshot.queryForObject("select count(*) from meta.analytics_partitions",Long.class);
                warehouse.writer.update("update dws.library_day set root_reservation_count=999");warehouse.writer.update("update meta.analytics_partitions set run_id=?",UUID.randomUUID());switched.set(true);return action.apply(snapshot);
            });}
        };
        var d=ReportContent.build(json.valueToTree(new AiAnalyticsTools(intercepted,access,CLOCK).report(owner,WEEK,null,null,null)));
        assertThat(switched).isTrue();assertThat(d.metrics().get(0).current()).isEqualTo("84");assertThat(d.metrics().get(0).previous()).isEqualTo("98");
    }
    @Test void pdfEmbedsChineseAndPaginatesCompleteLongEvidence()throws Exception{
        var ready=await(reports.create(owner,query()).id());byte[] bytes=new AiReportPdf().render(ready);Path dir=Path.of("target/ai5-pdf");Files.createDirectories(dir);Files.write(dir.resolve("weekly-report.pdf"),bytes);
        Files.writeString(Path.of("target/ai5-ui-fixture.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(ready));
        try(var pdf=org.apache.pdfbox.Loader.loadPDF(bytes)){
            assertThat(pdf.getNumberOfPages()).isGreaterThanOrEqualTo(3);String text=new org.apache.pdfbox.text.PDFTextStripper().getText(pdf);
            assertThat(text).contains("LibSeat 运营周报","核心指标","84","98","数据来源与复核",ready.id().toString());
            for(var p:ready.document().evidence().path("current").path("partitions"))assertThat(text.replaceAll("\\s","")).contains(p.path("inputRunId").asString());
            for(var page:pdf.getPages())for(var name:page.getResources().getFontNames())assertThat(page.getResources().getFont(name).isEmbedded()).isTrue();
            var renderer=new org.apache.pdfbox.rendering.PDFRenderer(pdf);for(int i=0;i<pdf.getNumberOfPages();i++)javax.imageio.ImageIO.write(renderer.renderImageWithDPI(i,100),"png",dir.resolve("page-"+(i+1)+".png").toFile());
        }
    }
    @Test void snapshotAndPdfKeepGenerationLocaleAcrossRequests() throws Exception {
        var request = query();
        var created = com.libseat.common.Messages.withLocale(Locale.US, () -> reports.create(owner, request));
        var ready = await(created.id());
        assertThat(ready.locale()).isEqualTo("en-US");
        assertThat(ready.document().metrics().getFirst().label()).isEqualTo("Root reservations");
        assertThat(reports.create(owner, request).locale()).isEqualTo("en-US");
        try (var pdf = org.apache.pdfbox.Loader.loadPDF(new AiReportPdf().render(ready))) {
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf))
                    .contains("LibSeat Operations Weekly Report", "Root reservations");
        }
    }
    @Test void migrationIsRepeatableAndPreservesReports()throws Exception{
        var ready = await(reports.create(owner, query()).id());
        String sql = Files.readString(Path.of("sql/migrations/20261127_ai_reports.sql"));
        String i18n = Files.readString(Path.of("sql/migrations/20261201_i18n.sql"));
        jdbc.execute("alter table ai_reports drop column locale");
        jdbc.execute("alter table users drop column preferred_locale");
        jdbc.execute(i18n);
        jdbc.execute(i18n);
        assertThat(reports.get(owner, ready.id()).locale()).isEqualTo("zh-CN");
        assertThat(reports.get(owner, ready.id()).status()).isEqualTo("READY");
        assertThat(jdbc.queryForObject("select preferred_locale from users where user_id=?", String.class, owner)).isNull();
        jdbc.execute("drop table ai_reports");
        jdbc.execute(sql);
        jdbc.execute(i18n);
        var migrated=await(reports.create(owner,query()).id());assertThat(migrated.status()).isEqualTo("READY");
        assertThat(jdbc.queryForObject("select count(*) from users",Long.class)).isEqualTo(2);
    }
}
