package com.libseat.ai;

import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.entity.*;
import com.libseat.repository.TestcontainersConfig;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;

/** Opt-in billing: real HTTP, DeepSeek, Ollama and an isolated business database. */
@EnabledIfEnvironmentVariable(named="LIBSEAT_LIVE_AI3_TEST",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "spring.docker.compose.enabled=false","app.scheduling.enabled=false","ai.provider=deepseek","ai.max-output-tokens=512","logging.level.com.libseat=INFO"})
@ActiveProfiles("test") @Import(TestcontainersConfig.class)
class AiLiveActionIntegrationTest {
    @Autowired FixtureRows fixtures;
    @LocalServerPort int port;

    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;
    @Autowired PasswordEncoder passwords;
    @Autowired Clock clock;
    @Autowired AiService chat;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    record Fixture(UUID owner,String userNo,UUID library,String libraryName) {}
    record Reply(String text,List<JsonNode> queries,List<JsonNode> proposals,JsonNode usage,long elapsedMs) {}

    @Test void realModelPreparesSelectedSeatAndCancellationButOnlyExplicitHttpConfirmationWrites() throws Exception {
        Fixture fixture=tx.execute(status -> fixture());UUID conversation=null;
        var evidence=new LinkedHashMap<String,Object>();
        try {
            String token=send("POST","/auth/login",Map.of("userNo",fixture.userNo(),"password","AI3-live-pass1!"),null).path("data").path("accessToken").asString();
            conversation=UUID.fromString(send("POST","/ai/conversations",null,token).path("data").path("id").asString());
            Reply query=stream(conversation,"查询"+fixture.libraryName()+"明天14点到16点有电源的安静区空位，只查询，先不要准备预约。",token);
            var seats=query.queries().stream().filter(q -> q.path("type").asString().equals("searchAvailableSeats")).findFirst().orElseThrow().path("data").path("items");
            assertThat(seats).hasSize(2);assertThat(query.proposals()).isEmpty();
            Reply prepare=stream(conversation,"就订第二个，请生成确认卡。",token);
            assertThat(prepare.proposals()).hasSize(1);var pending=prepare.proposals().getFirst();
            assertThat(pending.path("status").asString()).isEqualTo("PENDING");
            assertThat(pending.path("target").path("seat").path("id").asString()).isEqualTo(seats.get(1).path("id").asString());
            assertThat(count(fixture.owner(),"reservations")).isZero();
            String createId=pending.path("id").asString();
            var created=send("POST","/ai/actions/"+createId+"/confirm",Map.of(),token).path("data");
            assertThat(created.path("status").asString()).isEqualTo("SUCCEEDED");
            String reservation=created.path("result").path("id").asString();
            assertThat(send("POST","/ai/actions/"+createId+"/confirm",Map.of(),token).path("data").path("result").path("id").asString()).isEqualTo(reservation);
            assertThat(count(fixture.owner(),"reservations")).isEqualTo(1);
            Reply cancel=stream(conversation,"请把刚才那条预约取消，先生成取消确认卡。",token);
            assertThat(cancel.proposals()).hasSize(1);var cancelPending=cancel.proposals().getFirst();
            assertThat(cancelPending.path("type").asString()).isEqualTo("CANCEL");
            assertThat(cancelPending.path("target").path("reservationId").asString()).isEqualTo(reservation);
            assertThat(jdbc.queryForObject("select status::text from reservations where reservation_id=?",String.class,UUID.fromString(reservation))).isEqualTo("ACTIVE");
            String cancelId=cancelPending.path("id").asString();
            var cancelled=send("POST","/ai/actions/"+cancelId+"/confirm",Map.of(),token).path("data");
            assertThat(cancelled.path("status").asString()).isEqualTo("SUCCEEDED");
            assertThat(cancelled.path("result").path("status").asString()).isEqualTo("CANCELLED");
            assertThat(send("POST","/ai/actions/"+cancelId+"/confirm",Map.of(),token).path("data").path("id").asString()).isEqualTo(cancelId);
            assertThat(count(fixture.owner(),"reservations")).isEqualTo(1);assertThat(count(fixture.owner(),"notifications")).isEqualTo(2);
            var restored=send("GET","/ai/conversations/"+conversation,null,token).path("data");
            assertThat(restored.path("messages")).hasSize(6);assertThat(restored.path("actions")).hasSize(2);
            for(var action:restored.path("actions")) assertThat(action.path("status").asString()).isEqualTo("SUCCEEDED");
            evidence.put("turns",List.of(query,prepare,cancel));evidence.put("confirmedCreate",created);evidence.put("confirmedCancel",cancelled);
            evidence.put("writesRequireClick",true);evidence.put("duplicateConfirmationsReusedResults",true);evidence.put("historyMessages",6);
            evidence.put("completedAt",Instant.now().toString());
        } finally {
            if(conversation!=null) chat.delete(fixture.owner(),conversation);
            tx.executeWithoutResult(status -> {
                jdbc.update("delete from ai_actions where owner_id=?",fixture.owner());
                jdbc.update("delete from notifications where user_id=?",fixture.owner());jdbc.update("delete from reservations where user_id=?",fixture.owner());
                jdbc.update("delete from seats where library_id=?",fixture.library());jdbc.update("delete from libraries where library_id=?",fixture.library());
                jdbc.update("delete from users where user_id=?",fixture.owner());
            });
        }
        evidence.put("cleanupCompleted",true);
        Files.writeString(Path.of("target/ai3-live-evidence.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
    }
    long count(UUID owner,String table){return jdbc.queryForObject("select count(*) from "+table+" where user_id=?",Long.class,owner);}
    Fixture fixture(){
        var user=new UserRow();String suffix=UUID.randomUUID().toString().substring(0,8);user.setUserNo("AI3"+suffix);user.setRealName("验收读者");
        user.setEmail(suffix+"@example.test");user.setPasswordHash(passwords.encode("AI3-live-pass1!"));user.setRole(UserRole.STUDENT);user.setStatus(UserStatus.ACTIVE);fixtures.insert(user);
        var library=new LibraryRow();library.setName("AI3验收馆"+suffix);fixtures.insert(library);
        for(String number:List.of("A01","A02")){var seat=new SeatRow();seat.setLibraryId(library.getId());seat.setSeatNo(number);seat.setFloor((short)0);
            seat.setArea(SeatArea.QUIET);seat.setHasPower(true);seat.setQrToken(UUID.randomUUID().toString());fixtures.insert(seat);}
        return new Fixture(user.getId(),user.getUserNo(),library.getId(),library.getName());
    }
    Reply stream(UUID conversation,String message,String token)throws Exception{
        long started=System.nanoTime();var response=client.send(request("POST","/ai/conversations/"+conversation+"/messages",Map.of("message",message),token),HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.headers().firstValue("content-type").orElse("")).contains("text/event-stream");
        var text=new StringBuilder();var queries=new ArrayList<JsonNode>();var proposals=new ArrayList<JsonNode>();JsonNode usage=null;
        try(var reader=new BufferedReader(new InputStreamReader(response.body(),StandardCharsets.UTF_8))){
            String event="",line;while((line=reader.readLine())!=null){if(line.startsWith("event:"))event=line.substring(6).trim();else if(line.startsWith("data:")){
                var payload=json.readTree(line.substring(5).trim());switch(event){
                    case "delta" -> text.append(payload.path("text").asString());case "tool_result" -> queries.add(payload);
                    case "action_proposed" -> proposals.add(payload);case "done" -> usage=payload;
                    case "error" -> throw new AssertionError("Live action stream failed: "+payload.path("message").asString());default -> {}
                }
            }}
        }
        assertThat(usage).isNotNull();assertThat(usage.path("usageKnown").asBoolean()).isTrue();
        return new Reply(text.toString(),queries,proposals,usage,Duration.ofNanos(System.nanoTime()-started).toMillis());
    }
    JsonNode send(String method,String path,Object payload,String token)throws Exception{
        var result=json.readTree(client.send(request(method,path,payload,token),HttpResponse.BodyHandlers.ofString()).body());
        assertThat(result.path("code").asString()).isEqualTo("00000");return result;
    }
    HttpRequest request(String method,String path,Object payload,String token){
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).timeout(Duration.ofSeconds(75)).header("Content-Type","application/json");
        if(token!=null)builder.header("Authorization","Bearer "+token);
        return builder.method(method,payload==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
    }
}
