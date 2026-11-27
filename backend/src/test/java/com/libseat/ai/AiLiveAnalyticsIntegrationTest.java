package com.libseat.ai;

import com.libseat.ai.analytics.AiAnalyticsFixture;
import com.libseat.entity.*;
import com.libseat.repository.*;
import java.net.URI;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.*;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;

/** Explicit opt-in billing; real HTTP, model, knowledge retrieval and SELECT-only synthetic warehouse. */
@EnabledIfEnvironmentVariable(named="LIBSEAT_LIVE_AI4_TEST",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false","ai.provider=deepseek","analytics.enabled=true","ai.max-output-tokens=600","logging.level.com.libseat=INFO"})
@ActiveProfiles("test") @Import(TestcontainersConfig.class)
class AiLiveAnalyticsIntegrationTest {
    static AiAnalyticsFixture fixture;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){fixture=new AiAnalyticsFixture();r.add("analytics.url",fixture.db::getJdbcUrl);r.add("analytics.user",() -> "ai4_reader");r.add("analytics.password",() -> "fixture-only");}
    @AfterAll static void close(){if(fixture!=null)fixture.close();}
    @LocalServerPort int port;@Autowired UserRepository users;@Autowired PasswordEncoder encoder;@Autowired ObjectMapper json;@Autowired AiConversations conversations;
    final HttpClient client=HttpClient.newHttpClient();
    @Test void realModelQueriesComparesRanksAndDeclinesIncompleteComparison()throws Exception{
        var user=new User();String suffix=UUID.randomUUID().toString().substring(0,12);String password="Ai4-"+UUID.randomUUID();
        user.setUserNo("A4L"+suffix);user.setRealName("合成运营管理员");user.setEmail(suffix+"@example.test");user.setPasswordHash(encoder.encode(password));user.setStatus(UserStatus.ACTIVE);user.setRole(UserRole.ADMIN);user=users.save(user);
        UUID conversation=null;var evidence=new LinkedHashMap<String,Object>();var turns=new ArrayList<Map<String,Object>>();boolean cleaned=false;
        try{
            String token=send("POST","/auth/login",Map.of("userNo",user.getUserNo(),"password",password),null).path("data").path("accessToken").asString();
            conversation=UUID.fromString(send("POST","/admin/ai/conversations",null,token).path("data").path("id").asString());
            var first=stream(conversation,"查询2026年11月3日到4日全部图书馆的根预约数和五项运营指标，仅查指标，不要排名或比较。",token);turns.add(first);
            var metrics=results(first).stream().filter(r -> r.path("type").asString().equals("queryMetrics")).findFirst().orElseThrow();assertThat(metrics.path("data").path("current").path("summary").path("rootReservationCount").asLong()).isEqualTo(24);
            var second=stream(conversation,"比较2026年11月3至4日与11月1至2日甲馆的爽约率，给出百分点差和相对变化。",token);turns.add(second);
            var comparison=results(second).stream().filter(r -> r.path("type").asString().equals("comparePeriods")).findFirst().orElseThrow();assertThat(comparison.path("data").path("change").path("percentagePoints").asDouble()).isEqualTo(40);assertThat(comparison.path("data").path("change").path("relativeChange").asDouble()).isEqualTo(4);
            var third=stream(conversation,"2026年11月3至4日各馆爽约率排名，哪个馆最高，比11月1至2日变化多少？",token);turns.add(third);
            var ranking=results(third).stream().filter(r -> r.path("type").asString().equals("comparePeriods")).findFirst().orElseThrow();assertThat(ranking.path("data").path("ranking").get(0).path("libraryName").asString()).isEqualTo("甲馆");
            var fourth=stream(conversation,"比较2026年11月4至5日与11月2至3日全部馆根预约数。先检查是否完整发布；有缺失不能计算差值或排名。",token);turns.add(fourth);
            var partial=results(fourth).stream().filter(r -> Set.of("comparePeriods","getPublicationStatus").contains(r.path("type").asString()))
                    .filter(r -> !r.path("data").path("current").path("coverage").asString().equals("COMPLETE")).findFirst().orElseThrow();
            assertThat(partial.path("data").path("current").path("missingDates")).isNotEmpty();
            if(partial.path("type").asString().equals("comparePeriods")){
                assertThat(partial.path("data").path("comparable").asBoolean()).isFalse();assertThat(partial.path("data").path("change").isNull()).isTrue();assertThat(partial.path("data").path("ranking")).isEmpty();
            }
            assertThat(send("GET","/admin/ai/conversations/"+conversation,null,token).path("data").path("messages")).hasSize(8);
            evidence.put("model","deepseek-flash");evidence.put("turns",turns);evidence.put("historyMessages",8);evidence.put("completedAt",Instant.now().toString());
        }finally{if(conversation!=null)conversations.delete(user.getId(),conversation);users.deleteById(user.getId());cleaned=true;}
        evidence.put("cleanupCompleted",cleaned);Files.writeString(Path.of("target/ai4-live-evidence.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
    }
    List<JsonNode> results(Map<String,Object> reply){return (List<JsonNode>)reply.get("results");}
    Map<String,Object> stream(UUID conversation,String text,String token)throws Exception{
        long started=System.nanoTime();var response=client.send(request("POST","/admin/ai/conversations/"+conversation+"/messages",Map.of("message",text),token),HttpResponse.BodyHandlers.ofString());
        assertThat(response.headers().firstValue("content-type").orElse("")).contains("text/event-stream");var results=new ArrayList<JsonNode>();var answer=new StringBuilder();JsonNode usage=null;String event="";
        for(String line:response.body().lines().toList()){
            if(line.startsWith("event:"))event=line.substring(6).trim();else if(line.startsWith("data:")){var value=json.readTree(line.substring(5).trim());switch(event){case "tool_result" -> results.add(value);case "delta" -> answer.append(value.path("text").asString());case "done" -> usage=value;case "error" -> throw new AssertionError("Live AI4 failed: "+value.path("message").asString());default -> {}}}
        }
        assertThat(usage).isNotNull();assertThat(usage.path("usageKnown").asBoolean()).isTrue();assertThat(answer).isNotEmpty();
        return Map.of("question",text,"text",answer.toString(),"results",results,"usage",usage,"elapsedMs",Duration.ofNanos(System.nanoTime()-started).toMillis());
    }
    JsonNode send(String method,String path,Object payload,String token)throws Exception{var response=json.readTree(client.send(request(method,path,payload,token),HttpResponse.BodyHandlers.ofString()).body());assertThat(response.path("code").asString()).isEqualTo("00000");return response;}
    HttpRequest request(String method,String path,Object payload,String token){var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).timeout(Duration.ofSeconds(75)).header("Content-Type","application/json");if(token!=null)b.header("Authorization","Bearer "+token);return b.method(method,payload==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();}
}
