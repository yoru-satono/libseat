package com.libseat.ai.report;

import com.libseat.ai.AiProperties;
import com.libseat.ai.analytics.AiAnalyticsFixture;
import com.libseat.repository.TestcontainersConfig;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.*;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="LIBSEAT_LIVE_AI5_TEST",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","ai.enabled=true","ai.knowledge.enabled=false","analytics.enabled=true","logging.level.com.libseat=INFO"})
@ActiveProfiles("test") @Import(TestcontainersConfig.class)
class AiLiveReportIntegrationTest {
    static AiAnalyticsFixture warehouse;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){warehouse=new AiAnalyticsFixture();ReportFixture.publish(warehouse);r.add("analytics.url",warehouse.db::getJdbcUrl);r.add("analytics.user",() -> "ai4_reader");r.add("analytics.password",() -> "fixture-only");}
    @AfterAll static void close(){warehouse.close();}
    @LocalServerPort int port;@Autowired JdbcTemplate jdbc;@Autowired PasswordEncoder passwords;@Autowired AiProperties settings;
    final ObjectMapper json=new ObjectMapper();final HttpClient client=HttpClient.newHttpClient();
    @Test void realProviderCreatesCompleteAndPartialReportsAndDownloadsPersistedPdf()throws Exception{
        UUID owner=UUID.randomUUID();String userNo="AI5"+owner.toString().substring(0,8);
        jdbc.update("insert into users(user_id,user_no,real_name,password_hash,email,role,status) values(?,?,?,?,?,'ADMIN','ACTIVE')",owner,userNo,"合成周报管理员",passwords.encode("AI5-live-pass1!"),userNo+"@example.test");
        var evidence=new LinkedHashMap<String,Object>();var reports=new ArrayList<Map<String,Object>>();
        try{
            String token=send("POST","/auth/login",Map.of("userNo",userNo,"password","AI5-live-pass1!"),null).path("data").path("accessToken").asString();
            for(boolean partial:new boolean[]{false,true}){
                if(partial)warehouse.writer.update("delete from meta.analytics_partitions where business_date=?",ReportFixture.WEEK);
                var query=new AiReportView.Request(UUID.randomUUID(),ReportFixture.WEEK,null,null,null);
                var created=send("POST","/admin/ai/reports",query,token);assertThat(created.path("code").asString()).isEqualTo("00000");String id=created.path("data").path("id").asString();
                long end=System.nanoTime()+Duration.ofSeconds(75).toNanos();JsonNode report;
                do{Thread.sleep(200);report=send("GET","/admin/ai/reports/"+id,null,token).path("data");}while(report.path("status").asString().equals("GENERATING") && System.nanoTime()<end);
                assertThat(report.path("status").asString()).as(report.path("failureMessage").asString()).isEqualTo("READY");
                assertThat(report.path("provider").asString()).isEqualTo(settings.selectedProvider());assertThat(report.path("usageKnown").asBoolean()).isTrue();
                assertThat(report.path("document").path("metrics").get(0).path("current").asString()).isEqualTo(partial?"72":"84");
                assertThat(report.path("document").path("evidence").path("comparable").asBoolean()).isEqualTo(!partial);
                if(partial)assertThat(report.path("highlights").size()).isZero();
                assertThat(send("POST","/admin/ai/reports",query,token).path("data").path("id").asString()).isEqualTo(id);
                var pdf=client.send(request("GET","/admin/ai/reports/"+id+"/pdf",null,token),HttpResponse.BodyHandlers.ofByteArray());assertThat(pdf.headers().firstValue("content-type").orElse("")).contains("application/pdf");
                assertThat(pdf.statusCode()).isEqualTo(200);
                try (var document = org.apache.pdfbox.Loader.loadPDF(pdf.body())) {
                    assertThat(new org.apache.pdfbox.text.PDFTextStripper().getText(document))
                            .contains("运营周报", "根预约数");
                }
                if(!partial)Files.write(Path.of("target/ai5-live-"+settings.selectedProvider()+".pdf"),pdf.body());
                reports.add(Map.of("partial",partial,"status","READY","pdfVerified",true,
                        "model",report.path("model").asString(),"inputTokens",report.path("inputTokens").asInt(),
                        "outputTokens",report.path("outputTokens").asInt(),"durationMs",report.path("durationMs").asLong()));
            }
            evidence.put("provider",settings.selectedProvider());evidence.put("reports",reports);evidence.put("completedAt",Instant.now().toString());
        }finally{jdbc.update("delete from ai_reports where owner_id=?",owner);jdbc.update("delete from users where user_id=?",owner);}
        evidence.put("cleanupCompleted",true);Files.writeString(Path.of("target/ai5-live-"+settings.selectedProvider()+"-evidence.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
    }
    JsonNode send(String method,String path,Object body,String token)throws Exception{return json.readTree(client.send(request(method,path,body,token),HttpResponse.BodyHandlers.ofString()).body());}
    HttpRequest request(String method,String path,Object body,String token){var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).timeout(Duration.ofSeconds(20)).header("Content-Type","application/json");if(token!=null)b.header("Authorization","Bearer "+token);return b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();}
}
