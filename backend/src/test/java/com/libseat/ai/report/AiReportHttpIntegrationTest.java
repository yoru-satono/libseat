package com.libseat.ai.report;

import com.libseat.ai.AiProperties;
import com.libseat.ai.analytics.AiAnalyticsFixture;
import com.libseat.entity.*;
import com.libseat.repository.*;
import com.libseat.service.JwtService;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","ai.enabled=true","ai.provider=deepseek","ai.api-key=fixture-key","ai.knowledge.enabled=false","analytics.enabled=true"})
@ActiveProfiles("test") @Import(TestcontainersConfig.class)
class AiReportHttpIntegrationTest {
    static AiAnalyticsFixture warehouse;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){warehouse=new AiAnalyticsFixture();ReportFixture.publish(warehouse);r.add("analytics.url",warehouse.db::getJdbcUrl);r.add("analytics.user",() -> "ai4_reader");r.add("analytics.password",() -> "fixture-only");}
    @AfterAll static void close(){warehouse.close();}
    @LocalServerPort int port;@Autowired UserRepository users;@Autowired JwtService jwt;@Autowired AiProperties settings;
    @MockitoBean AiReportWriter writer;
    final HttpClient client=HttpClient.newHttpClient();final ObjectMapper json=new ObjectMapper();final List<User> created=new ArrayList<>();
    @AfterEach void cleanup(){settings.setEnabled(true);users.deleteAll(created);created.clear();}
    String token(UserRole role){var user=new User();String id=UUID.randomUUID().toString().substring(0,8);user.setUserNo(id);user.setRealName("合成管理员");user.setEmail(id+"@example.test");user.setPasswordHash("fixture");user.setRole(role);user.setStatus(UserStatus.ACTIVE);users.save(user);created.add(user);return jwt.generateAccessToken(user);}
    @Test void authenticatedOwnershipPdfAndDisabledReadContracts()throws Exception{
        when(writer.write(any(),any())).thenReturn(new AiReportWriter.Result(new ReportContent.Selection(List.of("F01","M01"),List.of("D01"),List.of("REVIEW_DATA_QUALITY")),"fixture",12,3));
        String owner=token(UserRole.ADMIN),other=token(UserRole.ADMIN),student=token(UserRole.STUDENT);
        assertThat(send("GET","",null,null).path("code").asString()).isEqualTo("A0100");
        assertThat(send("GET","",null,student).path("code").asString()).isEqualTo("A0301");
        var request=new AiReportView.Request(UUID.randomUUID(),ReportFixture.WEEK,null,0,"QUIET");
        var result=send("POST","",request,owner);assertThat(result.path("code").asString()).isEqualTo("00000");String id=result.path("data").path("id").asString();
        JsonNode report=null;for(int i=0;i<200;i++){report=send("GET","/"+id,null,owner).path("data");if(!report.path("status").asString().equals("GENERATING"))break;Thread.sleep(15);}
        assertThat(report.path("status").asString()).isEqualTo("READY");assertThat(report.path("document").path("metrics").get(0).path("current").asString()).isEqualTo("14");
        assertThat(send("POST","",request,owner).path("data").path("id").asString()).isEqualTo(id);
        assertThat(send("GET","/"+id,null,other).path("code").asString()).isEqualTo("A0410");
        assertThat(send("DELETE","/"+id,null,other).path("code").asString()).isEqualTo("A0410");
        var denied=client.send(request("GET","/"+id+"/pdf",null,other),HttpResponse.BodyHandlers.ofString());assertThat(json.readTree(denied.body()).path("code").asString()).isEqualTo("A0410");
        settings.setEnabled(false);
        var pdf=client.send(request("GET","/"+id+"/pdf",null,owner),HttpResponse.BodyHandlers.ofByteArray());assertThat(pdf.headers().firstValue("content-type").orElse("")).contains("application/pdf");assertThat(pdf.headers().firstValue("cache-control").orElse("")).contains("no-store");assertThat(new String(pdf.body(),0,5,java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        assertThat(send("GET","",null,owner).path("data").path("items").size()).isEqualTo(1);
        assertThat(send("POST","",new AiReportView.Request(UUID.randomUUID(),ReportFixture.WEEK,null,null,null),owner).path("code").asString()).isEqualTo("C0002");
        assertThat(send("DELETE","/"+id,null,owner).path("code").asString()).isEqualTo("00000");
        assertThat(send("GET","/"+id,null,owner).path("code").asString()).isEqualTo("A0410");
    }
    @Test void invalidWeekAndFloorAreRejectedBeforeModelCall()throws Exception{
        String token=token(UserRole.ADMIN);
        for(var q:List.of(new AiReportView.Request(UUID.randomUUID(),ReportFixture.WEEK.plusDays(1),null,null,null),new AiReportView.Request(UUID.randomUUID(),LocalDate.now().plusYears(1),null,null,null),new AiReportView.Request(UUID.randomUUID(),ReportFixture.WEEK,null,40000,null)))
            assertThat(send("POST","",q,token).path("code").asString()).isEqualTo("A0400");
        verifyNoInteractions(writer);
    }
    JsonNode send(String method,String path,Object body,String token)throws Exception{return json.readTree(client.send(request(method,path,body,token),HttpResponse.BodyHandlers.ofString()).body());}
    HttpRequest request(String method,String path,Object body,String token){var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/admin/ai/reports"+path)).timeout(Duration.ofSeconds(15)).header("Content-Type","application/json");if(token!=null)b.header("Authorization","Bearer "+token);return b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();}
}
