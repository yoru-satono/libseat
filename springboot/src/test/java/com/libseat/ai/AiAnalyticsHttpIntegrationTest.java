package com.libseat.ai;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.entity.*;
import com.libseat.repository.*;
import com.libseat.service.JwtService;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","ai.enabled=true","ai.api-key=fixture-key","ai.knowledge.enabled=false","ai.timeout=5s"})
@ActiveProfiles("test") @Import(TestcontainersConfig.class)
class AiAnalyticsHttpIntegrationTest {
    @Autowired FixtureRows fixtures;
    @LocalServerPort int port;@Autowired UserMapper users;@Autowired JwtService jwt;@Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired AiConversations conversations;
    @MockitoBean AiGateway gateway;
    final HttpClient client=HttpClient.newHttpClient();final List<UserRow> created=new ArrayList<>();UserRow admin;String token;
    @BeforeEach void setup(){admin=user(UserRole.ADMIN);token=jwt.generateAccessToken(admin);when(gateway.stream(any(AiGateway.Request.class))).thenAnswer(call -> {
        AiGateway.Request request=call.getArgument(0);assertThat(request.purpose()).isEqualTo(AiConversations.Purpose.ANALYTICS);assertThat(request.actions()).isEmpty();
        return Flux.just(new AiGateway.Chunk("这是运营结果",10,3));});}
    @AfterEach void cleanup(){for(var user:created)conversations.invalidateAnalytics(user.getId());created.forEach(fixtures::delete);}
    UserRow user(UserRole role){var u=new UserRow();String id=UUID.randomUUID().toString().substring(0,12);u.setUserNo("A4"+id);u.setRealName("合成管理员");u.setEmail(id+"@example.test");u.setPasswordHash("fixture");u.setRole(role);u.setStatus(UserStatus.ACTIVE);u=fixtures.insert(u);created.add(u);return u;}
    @Test void adminOwnershipPurposeAndStreamingAreEnforced()throws Exception{
        assertThat(body(send("GET","/admin/ai/status",null,null)).path("code").asString()).isEqualTo("A0100");
        var student=jwt.generateAccessToken(user(UserRole.STUDENT));assertThat(body(send("GET","/admin/ai/status",null,student)).path("code").asString()).isEqualTo("A0301");
        String id=create();assertThat(body(send("GET","/ai/conversations/"+id,null,token)).path("code").asString()).isEqualTo("A0410");
        String personal=body(send("POST","/ai/conversations",null,token)).path("data").path("id").asString();
        assertThat(body(send("GET","/admin/ai/conversations/"+personal,null,token)).path("code").asString()).isEqualTo("A0410");
        var other=jwt.generateAccessToken(user(UserRole.ADMIN));assertThat(body(send("GET","/admin/ai/conversations/"+id,null,other)).path("code").asString()).isEqualTo("A0410");
        var response=send("POST","/admin/ai/conversations/"+id+"/messages","{\"message\":\"查最近七天\"}",token);
        assertThat(response.headers().firstValue("content-type").orElse("")).contains("text/event-stream");assertThat(response.body()).contains("event:done","这是运营结果");
        assertThat(body(send("GET","/admin/ai/conversations/"+id,null,token)).path("data").path("messages")).hasSize(2);
        jdbc.update("update users set role='STUDENT' where user_id=?",admin.getId());assertThat(body(send("GET","/admin/ai/conversations/"+id,null,token)).path("code").asString()).isEqualTo("A0301");
        conversations.delete(admin.getId(),UUID.fromString(personal));
    }
    @Test void revocationDuringGenerationSuppressesUndeliveredDataAndInvalidatesHistory()throws Exception{
        var started=new CountDownLatch(1);Sinks.Many<AiGateway.Chunk> chunks=Sinks.many().unicast().onBackpressureBuffer();
        when(gateway.stream(any(AiGateway.Request.class))).thenReturn(chunks.asFlux().doOnSubscribe(s -> started.countDown()));
        String id=create();var future=client.sendAsync(request("POST","/admin/ai/conversations/"+id+"/messages","{\"message\":\"查指标\"}",token),HttpResponse.BodyHandlers.ofString());
        assertThat(started.await(3,TimeUnit.SECONDS)).isTrue();jdbc.update("update users set role='STUDENT' where user_id=?",admin.getId());
        chunks.tryEmitNext(new AiGateway.Chunk("不应泄露的新结果",10,3));chunks.tryEmitComplete();
        assertThat(future.get(5,TimeUnit.SECONDS).body()).doesNotContain("不应泄露的新结果","event:done");
        jdbc.update("update users set role='ADMIN' where user_id=?",admin.getId());assertThat(body(send("GET","/admin/ai/conversations/"+id,null,token)).path("code").asString()).isEqualTo("A0410");
    }
    @Test void numericNarrativeAndHistoryAreRenderedFromFactsRatherThanModelText()throws Exception{
        var period=Map.of("dateFrom","2026-11-03","dateTo","2026-11-03","coverage","COMPLETE","publishedDays",1,"summary",Map.of("rootReservationCount",7));
        var result=new AiQueryResult(UUID.fromString("00000000-0000-0000-0000-000000000007"),"queryMetrics",Map.of(),OffsetDateTime.now(),Map.of("current",period,"metric","ROOT_RESERVATIONS"));
        when(gateway.stream(any(AiGateway.Request.class))).thenReturn(Flux.just(new AiGateway.Chunk("",0,0,result),new AiGateway.Chunk("模型误称有999条预约和缺少发布",10,3)));
        String id=create();var response=send("POST","/admin/ai/conversations/"+id+"/messages","{\"message\":\"查根预约数\"}",token);
        assertThat(response.body()).contains("event:done");
        // Check narrative text: random request/conversation identifiers may legitimately contain "999".
        String narrative=response.body().lines().filter(line->line.startsWith("data:"))
            .map(line->json.readTree(line.substring(5))).filter(node->node.has("text"))
            .map(node->node.path("text").asString()).collect(java.util.stream.Collectors.joining());
        assertThat(narrative).contains("根预约数：7").doesNotContain("999","模型误称");
        var history=body(send("GET","/admin/ai/conversations/"+id,null,token)).path("data").path("messages").get(1).path("content").asString();
        assertThat(history).contains("根预约数：7").doesNotContain("999");
    }
    String create()throws Exception{return body(send("POST","/admin/ai/conversations",null,token)).path("data").path("id").asString();}
    HttpRequest request(String method,String path,String content,String bearer){var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).timeout(Duration.ofSeconds(10)).header("Content-Type","application/json");if(bearer!=null)b.header("Authorization","Bearer "+bearer);return b.method(method,content==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(content)).build();}
    HttpResponse<String> send(String method,String path,String content,String bearer)throws Exception{return client.send(request(method,path,content,bearer),HttpResponse.BodyHandlers.ofString());}
    JsonNode body(HttpResponse<String> response){return json.readTree(response.body());}
}
