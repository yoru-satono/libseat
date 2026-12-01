package com.libseat.ai;

import com.libseat.ai.analytics.AiAnalyticsFixture;
import com.libseat.entity.*;
import com.libseat.repository.TestcontainersConfig;
import jakarta.persistence.EntityManager;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;

/** Explicit billing gate. Real Google model, authenticated HTTP and isolated synthetic business/warehouse data. */
@EnabledIfEnvironmentVariable(named="LIBSEAT_LIVE_GEMINI_TEST",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.docker.compose.enabled=false","app.scheduling.enabled=false",
        "ai.enabled=true","ai.provider=gemini","ai.max-output-tokens=1024","analytics.enabled=true","logging.level.com.libseat=INFO"})
@ActiveProfiles("test") @Import(TestcontainersConfig.class)
class AiLiveGeminiIntegrationTest {
    static AiAnalyticsFixture warehouse;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){warehouse=new AiAnalyticsFixture();r.add("analytics.url",warehouse.db::getJdbcUrl);r.add("analytics.user",() -> "ai4_reader");r.add("analytics.password",() -> "fixture-only");}
    @AfterAll static void close(){if(warehouse!=null)warehouse.close();}
    @LocalServerPort int port;@Autowired TransactionTemplate tx;@Autowired EntityManager em;@Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;@Autowired ObjectMapper json;@Autowired AiProperties properties;@Autowired org.springframework.ai.chat.model.ChatModel model;@Autowired AiConversations conversations;
    final HttpClient client=HttpClient.newHttpClient();
    record Fixture(UUID owner,String userNo,UUID library,String name){}
    record Reply(String text,List<JsonNode> results,List<JsonNode> proposals,List<JsonNode> knowledge,JsonNode usage,long elapsedMs){}
    @Test void realGeminiChatQueriesConfirmedActionsAndAnalytics()throws Exception{
        Fixture fixture=tx.execute(status -> {
            var user=new User();String suffix=UUID.randomUUID().toString().substring(0,8);user.setUserNo("GEM"+suffix);user.setRealName("合成验收管理员");user.setEmail(suffix+"@example.test");user.setPasswordHash(passwords.encode("Gemini-live-test1!"));user.setStatus(UserStatus.ACTIVE);user.setRole(UserRole.ADMIN);em.persist(user);
            var library=new Library();library.setName("Gemini验收馆"+suffix);em.persist(library);
            var seat=new Seat();seat.setLibrary(library);seat.setSeatNo("G01");seat.setFloor((short)0);seat.setArea(SeatArea.QUIET);seat.setHasPower(true);seat.setQrToken(UUID.randomUUID().toString());em.persist(seat);em.flush();return new Fixture(user.getId(),user.getUserNo(),library.getId(),library.getName());
        });
        var ids=new ArrayList<UUID>();var turns=new ArrayList<Reply>();var evidence=new LinkedHashMap<String,Object>();
        try{
            assertThat(properties.selectedProvider()).isEqualTo("gemini");String token=send("POST","/auth/login",Map.of("userNo",fixture.userNo(),"password","Gemini-live-test1!"),null).path("data").path("accessToken").asString();
            UUID chat=UUID.fromString(send("POST","/ai/conversations",null,token).path("data").path("id").asString());ids.add(chat);
            var greeting=stream("/ai",chat,"用中文简短打个招呼，不查询业务。",token);turns.add(greeting);assertThat(greeting.text()).isNotBlank();
            var knowledge=stream("/ai",chat,"普通用户最晚什么时候可以取消预约？只解释固定规则，并注明知识来源编号。",token);
            turns.add(knowledge);
            var sources = knowledge.knowledge().stream()
                    .filter(event -> event.path("status").asString().equals("available"))
                    .flatMap(event -> event.path("sources").valueStream())
                    .toList();
            assertThat(sources).anySatisfy(source -> {
                assertThat(source.path("sectionId").asString()).isEqualTo("cancel-booking");
                assertThat(knowledge.text()).contains("[" + source.path("number").asInt() + "]");
            });
            assertThat(knowledge.text()).contains("30");
            var query=stream("/ai",chat,"查询"+fixture.name()+"明天14点到16点有电源的安静区空位，只查询，先不准备操作。",token);turns.add(query);
            assertThat(query.results()).anyMatch(r -> r.path("type").asString().equals("searchAvailableSeats"));assertThat(query.proposals()).isEmpty();
            var prepare=stream("/ai",chat,"就订这个座位，请生成预约确认卡。",token);turns.add(prepare);
            var pending=prepare.proposals().stream().filter(p -> p.path("type").asString().equals("CREATE")).findFirst().orElseThrow();assertThat(count(fixture.owner(),"reservations")).isZero();
            var created=send("POST","/ai/actions/"+pending.path("id").asString()+"/confirm",Map.of(),token).path("data");assertThat(created.path("status").asString()).isEqualTo("SUCCEEDED");
            assertThat(send("POST","/ai/actions/"+pending.path("id").asString()+"/confirm",Map.of(),token).path("data")).isEqualTo(created);assertThat(count(fixture.owner(),"reservations")).isEqualTo(1);
            var cancellation=stream("/ai",chat,"请取消刚才的预约，先生成取消确认卡。",token);turns.add(cancellation);
            var cancel=cancellation.proposals().stream().filter(p -> p.path("type").asString().equals("CANCEL")).findFirst().orElseThrow();
            assertThat(jdbc.queryForObject("select status::text from reservations where user_id=?",String.class,fixture.owner())).isEqualTo("ACTIVE");
            assertThat(send("POST","/ai/actions/"+cancel.path("id").asString()+"/confirm",Map.of(),token).path("data").path("result").path("status").asString()).isEqualTo("CANCELLED");
            UUID analytics=UUID.fromString(send("POST","/admin/ai/conversations",null,token).path("data").path("id").asString());ids.add(analytics);
            var comparison=stream("/admin/ai",analytics,"比较2026年11月3至4日和11月1至2日甲馆的爽约率。",token);turns.add(comparison);
            var facts=comparison.results().stream().filter(r -> r.path("type").asString().equals("comparePeriods")).findFirst().orElseThrow();assertThat(facts.path("data").path("change").path("percentagePoints").asDouble()).isEqualTo(40);
            assertThat(comparison.text()).contains("40 个百分点");assertThat(count(fixture.owner(),"notifications")).isEqualTo(2);
            evidence.put("provider","gemini");evidence.put("model",model.getOptions().getModel());evidence.put("turns",turns.stream().map(turn -> Map.of(
                    "inputTokens",turn.usage().path("inputTokens").asInt(),
                    "outputTokens",turn.usage().path("outputTokens").asInt(),
                    "elapsedMs",turn.elapsedMs())).toList());evidence.put("knowledgeCitationVerified",true);evidence.put("writesRequireClick",true);evidence.put("completedAt",Instant.now().toString());
        }finally{
            for(var id:ids)try{conversations.delete(fixture.owner(),id);}catch(RuntimeException ignored){}
            tx.executeWithoutResult(status -> {for(String table:List.of("ai_actions","notifications","reservations"))jdbc.update("delete from "+table+" where "+(table.equals("ai_actions")?"owner_id":"user_id")+"=?",fixture.owner());jdbc.update("delete from seats where library_id=?",fixture.library());jdbc.update("delete from libraries where library_id=?",fixture.library());jdbc.update("delete from users where user_id=?",fixture.owner());});
        }
        evidence.put("cleanupCompleted",true);Files.writeString(Path.of("target/gemini-live-evidence.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
    }
    long count(UUID owner,String table){return jdbc.queryForObject("select count(*) from "+table+" where user_id=?",Long.class,owner);}
    Reply stream(String prefix,UUID id,String message,String token)throws Exception{
        long started=System.nanoTime();var response=client.send(request("POST",prefix+"/conversations/"+id+"/messages",Map.of("message",message),token),HttpResponse.BodyHandlers.ofString());
        assertThat(response.headers().firstValue("content-type").orElse("")).contains("text/event-stream");String event="";var text=new StringBuilder();var results=new ArrayList<JsonNode>();var proposals=new ArrayList<JsonNode>();var knowledge=new ArrayList<JsonNode>();JsonNode usage=null;
        for(String line:response.body().lines().toList())if(line.startsWith("event:"))event=line.substring(6).strip();else if(line.startsWith("data:")){var value=json.readTree(line.substring(5).strip());switch(event){case "delta" -> text.append(value.path("text").asString());case "tool_result" -> results.add(value);case "action_proposed" -> proposals.add(value);case "knowledge_sources" -> knowledge.add(value);case "done" -> usage=value;case "error" -> throw new AssertionError("Gemini stream failed: "+value.path("message").asString());default -> {}}}
        assertThat(usage).isNotNull();assertThat(usage.path("usageKnown").asBoolean()).isTrue();return new Reply(text.toString(),results,proposals,knowledge,usage,Duration.ofNanos(System.nanoTime()-started).toMillis());
    }
    JsonNode send(String method,String path,Object body,String token)throws Exception{var result=json.readTree(client.send(request(method,path,body,token),HttpResponse.BodyHandlers.ofString()).body());assertThat(result.path("code").asString()).isEqualTo("00000");return result;}
    HttpRequest request(String method,String path,Object body,String token){var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).timeout(Duration.ofSeconds(75)).header("Content-Type","application/json");if(token!=null)b.header("Authorization","Bearer "+token);return b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();}
}
