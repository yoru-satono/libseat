package com.libseat.analytics.online;

import com.libseat.ai.*;
import com.libseat.ai.analytics.*;
import com.libseat.ai.report.*;
import com.libseat.entity.*;
import com.libseat.repository.UserRepository;
import com.libseat.service.JwtService;
import com.libseat.exception.BusinessException;
import com.libseat.common.ErrorCode;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import reactor.core.publisher.Flux;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false",
 "analytics.mode=online","analytics.enabled=true","ai.enabled=true","ai.provider=deepseek","ai.api-key=fixture","ai.knowledge.enabled=false"})
@ActiveProfiles("prod")
class OnlineAdaptersHttpTest {
    static OnlineFixture f;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){
        f=new OnlineFixture();r.add("spring.datasource.url",f.db::getJdbcUrl);r.add("spring.datasource.username",f.db::getUsername);r.add("spring.datasource.password",f.db::getPassword);
        r.add("analytics.url",f.db::getJdbcUrl);r.add("analytics.user",()->"online_test_reader");r.add("analytics.password",()->"fixture-only");
    }
    @AfterAll static void close(){if(f!=null)f.close();}
    @Autowired UserRepository users;@Autowired JwtService jwt;@Autowired AiAnalyticsTools tools;
    @Autowired AiProperties settings;
    @MockitoSpyBean OnlineAnalyticsService kernel;
    @MockitoBean AiGateway gateway;@MockitoBean AiReportWriter writer;
    @LocalServerPort int port;
    final ObjectMapper json=new ObjectMapper();final HttpClient client=HttpClient.newHttpClient();String token;User admin;
    @BeforeEach void setup()throws Exception{
        settings.setEnabled(true);
        f.load(f.document("cases.json").path("cases").get(0));
        admin=user(UserRole.ADMIN);token=jwt.generateAccessToken(admin);
        when(writer.write(any(),any())).thenAnswer(call->{ReportContent.Document d=call.getArgument(0);return new AiReportWriter.Result(new ReportContent.Selection(List.of("F01","M01"),List.of(),List.of("REVIEW_DATA_QUALITY")),"fixture",10,2);});
        when(gateway.stream(any(AiGateway.Request.class))).thenAnswer(call->{var data=tools.query(admin.getId(),new AiAnalyticsTools.Query(LocalDate.of(2026,11,19),LocalDate.of(2026,11,19),null,null,null,null,null,null));
            return Flux.just(new AiGateway.Chunk("untrusted 999",10,2,new AiQueryResult(UUID.randomUUID(),"queryMetrics",Map.of(),OffsetDateTime.now(),data)));});
    }
    User user(UserRole role){var u=new User();String id=UUID.randomUUID().toString().substring(0,12);u.setUserNo(id);u.setRealName("fixture");u.setEmail(id+"@fixture.invalid");u.setPasswordHash("fixture");u.setRole(role);u.setStatus(UserStatus.ACTIVE);return users.save(u);}
    HttpResponse<String> send(String method,String path,Object body,String bearer,String language)throws Exception{
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).timeout(Duration.ofSeconds(20)).header("Accept-Language",language).header("Content-Type","application/json");
        if(bearer!=null)b.header("Authorization","Bearer "+bearer);
        return client.send(b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    JsonNode data(String method,String path,Object body,String bearer)throws Exception{return json.readTree(send(method,path,body,bearer,"en-US").body());}
    @Test void dashboardToolsSseAndReportShareBusinessFactsWithoutWarehouse()throws Exception{
        String path="/admin/analytics/dashboard?dateFrom=2026-11-19&dateTo=2026-11-19";
        var dash=data("GET",path,null,token).path("data");assertThat(dash.path("metadata").path("contractVersion").asString()).isEqualTo("online-v1");
        assertThat(dash.path("metadata").path("metricVersion").asString()).isEqualTo("2.0");
        assertThat(dash.path("period").path("summary").path("checkedInUserCount").asInt()).isEqualTo(1);
        var process=data("GET","/admin/analytics/waitlist-process?dateFrom=2026-11-19&dateTo=2026-11-19",null,token).path("data");
        var processTool=json.readTree(json.writeValueAsString(tools.waitlistProcess(admin.getId(),new AiAnalyticsTools.ProcessQuery(LocalDate.of(2026,11,19),LocalDate.of(2026,11,19),null,null,null))));
        for(String key:List.of("coverage","notifiedConversion","terminalReasons","creationToTermination","creationToConversion"))assertThat(process.path(key)).isEqualTo(processTool.path(key));
        assertThat(process.path("notifiedConversion").path("rate").isNull()).isTrue();
        assertThat(dash.path("period").path("summary").path("rootReservationCount").asInt()).isEqualTo(1);assertThat(dash.path("hours")).isEmpty();
        assertThat(data("GET",path+"&includeHours=true",null,token).path("data").path("hours")).hasSize(24);
        assertThat(data("GET","/admin/ai/status",null,token).path("data").path("analyticsMode").asString()).isEqualTo("online");
        var comparison=data("GET","/admin/analytics/comparison?dateFrom=2026-11-19&dateTo=2026-11-19&groupBy=LIBRARY",null,token).path("data");
        assertThat(comparison.path("current").path("summary")).isEqualTo(dash.path("period").path("summary"));
        assertThat(comparison.path("comparable").asBoolean()).isTrue();
        assertThat(tools.status(admin.getId(),new AiAnalyticsTools.Status())).containsEntry("available",true);
        String id=data("POST","/admin/ai/conversations",null,token).path("data").path("id").asString();
        String stream=send("POST","/admin/ai/conversations/"+id+"/messages",Map.of("message","metrics"),token,"en-US").body();
        assertThat(stream).contains("event:done","online-v1","Live business data").doesNotContain("untrusted 999");
        var query=new AiReportView.Request(UUID.randomUUID(),LocalDate.of(2026,11,16),null,null,null);
        var created=data("POST","/admin/ai/reports",query,token).path("data");var ready=await(created.path("id").asString());
        assertThat(ready.path("status").asString()).isEqualTo("READY");assertThat(ready.path("templateVersion").asString()).isEqualTo("weekly-online-v1");
        var saved=ready.path("document").path("evidence");
        assertThat(saved.path("metadata").path("metricVersion").asString()).isEqualTo("1.0");
        assertThat(saved.path("current").path("summary").has("checkedInUserCount")).isFalse();
        assertThat(saved.path("current").has("buckets")).isFalse();
        assertThat(saved.path("changes")).hasSize(5);
        assertThat(ready.path("document").path("metrics")).hasSize(5);
        for(String key:List.of("rootReservationCount","checkinRate","noShowRate","usageMinutes","waitlistConversionRate"))
            assertThat(saved.path("current").path("summary").path(key)).isEqualTo(dash.path("period").path("summary").path(key));
        assertThat(ready.path("document").path("evidence").has("metadata")).isTrue();
        assertThat(data("POST","/admin/ai/reports",query,token).path("data").path("id")).isEqualTo(ready.path("id"));
        String reportPath="/admin/ai/reports/"+ready.path("id").asString();
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+reportPath+"/pdf")).header("Authorization","Bearer "+token).build();
        byte[] pdf=client.send(request,HttpResponse.BodyHandlers.ofByteArray()).body();
        try(var doc=org.apache.pdfbox.Loader.loadPDF(pdf)){assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(doc)).contains("Live business data").doesNotContain("Published");}
        // A later business update never changes an already stored report snapshot.
        f.writer.execute("update reservations set status='CANCELLED'");assertThat(data("GET",reportPath,null,token).path("data").path("document")).isEqualTo(ready.path("document"));
        assertThat(data("GET",reportPath,null,jwt.generateAccessToken(user(UserRole.ADMIN))).path("code").asString()).isEqualTo("A0410");
    }
    @Test void rejectsUnauthorizedAndPreservesBusyReasonAcrossSse()throws Exception{
        assertThat(data("GET","/admin/analytics/filters",null,null).path("code").asString()).isEqualTo("A0100");
        assertThat(data("GET","/admin/analytics/filters",null,jwt.generateAccessToken(user(UserRole.STUDENT))).path("code").asString()).isEqualTo("A0301");
        when(gateway.stream(any(AiGateway.Request.class))).thenReturn(Flux.error(new IllegalStateException("wrapped",new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,"fixture","ANALYTICS_BUSY",Map.of()))));
        String id=data("POST","/admin/ai/conversations",null,token).path("data").path("id").asString();
        String stream=send("POST","/admin/ai/conversations/"+id+"/messages",Map.of("message","query"),token,"en-US").body();
        assertThat(stream).contains("ANALYTICS_BUSY","Retry manually later").doesNotContain("event:done");
    }
    @Test void emptyAndInProgressRemainDistinctFromFailures()throws Exception{
        var empty=data("GET","/admin/analytics/dashboard?dateFrom=2026-11-01&dateTo=2026-11-01",null,token).path("data").path("period");
        assertThat(empty.path("dataStatus").asString()).isEqualTo("EMPTY");
        assertThat(empty.path("summary").path("rootReservationCount").asInt()).isZero();
        assertThat(empty.path("summary").path("checkinRate").isNull()).isTrue();
        String today=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
        var current=data("GET","/admin/analytics/comparison?dateFrom="+today+"&dateTo="+today,null,token).path("data");
        assertThat(current.path("current").path("periodStatus").asString()).isEqualTo("IN_PROGRESS");
        assertThat(current.path("comparable").asBoolean()).isFalse();
        assertThat(current.path("changes").valueStream()).allMatch(JsonNode::isNull);assertThat(current.path("ranking")).isEmpty();
    }
    @Test void busyReportTerminatesWithoutCallingWriterOrRetrying()throws Exception{
        doThrow(new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,"fixture","ANALYTICS_BUSY",Map.of()))
                .when(kernel).report(any(),any(),any(),any(),any());
        var query=new AiReportView.Request(UUID.randomUUID(),LocalDate.of(2026,11,16),null,null,null);
        var report=await(data("POST","/admin/ai/reports",query,token).path("data").path("id").asString());
        assertThat(report.path("status").asString()).isEqualTo("FAILED");
        assertThat(report.path("failureCode").asString()).isEqualTo("BUSY");
        assertThat(report.path("failureMessage").asString()).contains("Retry manually later");
        verify(writer,never()).write(any(),any());verify(kernel).report(any(),any(),any(),any(),any());
    }
    @Test void storedLegacyReportSurvivesOnlineModeAndDisabledAiWithoutQueryingSources()throws Exception{
        // Historical weekly-v1 JSONB shape, with no online metadata or period-status fields.
        var period=json.readTree("""
            {"dateFrom":"2026-11-16","dateTo":"2026-11-22","coverage":"COMPLETE","publishedDays":7,
             "missingDates":[],"partitions":[{"businessDate":"2026-11-19","modelRunId":"legacy-model",
              "inputRunId":"legacy-input","asOf":"2026-11-23T00:00:00Z","generatedAt":"2026-11-23T01:00:00Z","quality":"PASS"}],
             "asOfFrom":"2026-11-23T00:00:00Z","asOfTo":"2026-11-23T00:00:00Z","quality":"PASS","daily":[],
             "summary":{"rootReservationCount":84,"checkinRate":0.75,"noShowRate":0.25,"usageMinutes":60,"waitlistConversionRate":null}}
            """);
        var evidence=json.createObjectNode();evidence.set("current",period);evidence.set("previous",period.deepCopy());
        evidence.set("filter",json.readTree("{\"libraryName\":\"旧馆\",\"libraryId\":null,\"floor\":null,\"area\":null}"));
        evidence.put("comparable",false);
        var document=com.libseat.common.Messages.withLocale(Locale.SIMPLIFIED_CHINESE,()->ReportContent.build(evidence));
        UUID id=UUID.randomUUID();var query=new AiReportView.Request(UUID.randomUUID(),LocalDate.of(2026,11,16),null,null,null);
        f.writer.update("""
            insert into ai_reports(report_id,owner_id,request_id,query,filter_hash,status,document,selection,provider,model,
                prompt_version,template_version,created_at,completed_at,locale)
            values(?,?,?,?::jsonb,'fixture','READY',?::jsonb,?::jsonb,'fixture','fixture','weekly-v1','weekly-v1',now(),now(),'zh-CN')
            """,id,admin.getId(),query.requestId(),json.writeValueAsString(query),json.writeValueAsString(document),
            json.writeValueAsString(new ReportContent.Selection(List.of("M01"),List.of(),List.of("REVIEW_DATA_QUALITY"))));
        settings.setEnabled(false);clearInvocations(kernel,writer);
        String path="/admin/ai/reports/"+id;
        assertThat(data("GET",path,null,token).path("data").path("document")).isEqualTo(json.valueToTree(document));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path+"/pdf")).header("Authorization","Bearer "+token).build();
        try(var pdf=org.apache.pdfbox.Loader.loadPDF(client.send(request,HttpResponse.BodyHandlers.ofByteArray()).body())){
            assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(pdf)).contains("84","legacy-model","旧馆").doesNotContain("Live business data");
        }
        verifyNoInteractions(kernel,writer);
    }
    JsonNode await(String id)throws Exception{JsonNode result=null;for(int i=0;i<200;i++){result=data("GET","/admin/ai/reports/"+id,null,token).path("data");if(!result.path("status").asString().equals("GENERATING"))return result;Thread.sleep(20);}throw new AssertionError(result);}
    @Test void waitlistProcessFactsReachHttpToolsAndServerRenderedSse() throws Exception {
        UUID id=UUID.randomUUID();
        f.writer.update("insert into waitlists(waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at) select ?,user_id,seat_id,date,start_time,end_time,'CONVERTED','2026-11-19T12:00:00+08:00' from reservations limit 1",id);
        f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,to_status,event_type) values(?,'2026-11-19T08:00:00+08:00','WAITING','CREATED')",id);
        f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,from_status,to_status,event_type,offered_start_time,offered_end_time,notification_deadline) values(?,'2026-11-19T08:10:00+08:00','WAITING','NOTIFIED','NOTIFIED','10:00','11:00','2026-11-19T08:15:00+08:00')",id);
        f.writer.update("insert into waitlist_events(waitlist_id,occurred_at,from_status,to_status,event_type,terminal_reason,conversion_source) values(?,'2026-11-19T08:12:00+08:00','NOTIFIED','CONVERTED','TERMINATED','CONVERTED','RESERVATION_MATCH')",id);
        String path="/admin/analytics/waitlist-process?dateFrom=2026-11-19&dateTo=2026-11-19";
        var http=data("GET",path,null,token).path("data");
        var facts=tools.waitlistProcess(admin.getId(),new AiAnalyticsTools.ProcessQuery(LocalDate.of(2026,11,19),LocalDate.of(2026,11,19),null,null,null));
        var tool=json.readTree(json.writeValueAsString(facts));
        for(String key:List.of("coverage","notifiedConversion","pendingNotifiedCount","terminalReasons","creationToTermination","creationToConversion"))assertThat(http.path(key)).isEqualTo(tool.path(key));
        assertThat(http.path("notifiedConversion").path("rate").decimalValue()).isEqualByComparingTo("1");
        assertThat(data("GET",path,null,jwt.generateAccessToken(user(UserRole.STUDENT))).path("code").asString()).isEqualTo("A0301");
        when(gateway.stream(any(AiGateway.Request.class))).thenReturn(Flux.just(new AiGateway.Chunk("untrusted 999",10,2,new AiQueryResult(UUID.randomUUID(),"getWaitlistProcess",Map.of(),OffsetDateTime.now(),facts))));
        String conversation=data("POST","/admin/ai/conversations",null,token).path("data").path("id").asString();
        String stream=send("POST","/admin/ai/conversations/"+conversation+"/messages",Map.of("message","process"),token,"en-US").body();
        assertThat(stream).contains("event:done","Waitlist process","100%","Regular booking match","12").doesNotContain("untrusted 999");
    }

    @Test void explorationRoutesArePaginatedAuthorizedAndKeepWeeklyProjectionFrozen()throws Exception {
        var list=data("GET","/admin/analytics/reservation-records?dateFrom=2026-11-19&dateTo=2026-11-19&cohort=CHECKED",null,token).path("data");
        assertThat(list.path("total").asInt()).isEqualTo(1);assertThat(list.path("items")).hasSize(1);
        assertThat(list.toString()).doesNotContain("userId","email","userNo");
        var buckets=data("GET","/admin/analytics/dashboard?dateFrom=2026-11-19&dateTo=2026-11-19&granularity=MONTH",null,token).path("data").path("period");
        assertThat(buckets.path("granularity").asString()).isEqualTo("MONTH");assertThat(buckets.path("buckets")).hasSize(1);
        var rank=data("GET","/admin/analytics/comparison?dateFrom=2026-11-19&dateTo=2026-11-19&compare=false&groupBy=LIBRARY&metric=CHECKIN_RATE&excludeSmallSamples=true",null,token).path("data");
        assertThat(rank.path("previous").isNull()).isTrue();assertThat(rank.path("ranking")).isEmpty();assertThat(rank.path("excludedLibraries").asInt()).isEqualTo(1);
        assertThat(data("GET","/admin/analytics/reservation-records?dateFrom=2026-11-19&dateTo=2026-11-19&pageSize=101",null,token).path("code").asString()).isEqualTo("A0400");
        assertThat(data("GET","/admin/analytics/waitlist-records?dateFrom=2026-11-19&dateTo=2026-11-19",null,jwt.generateAccessToken(user(UserRole.STUDENT))).path("code").asString()).isEqualTo("A0301");
    }

}
