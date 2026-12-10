package com.libseat.ai;

import com.libseat.entity.User;
import com.libseat.entity.UserRole;
import com.libseat.entity.UserStatus;
import com.libseat.ai.knowledge.*;
import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import com.libseat.ai.action.*;
import com.libseat.entity.Library;
import com.libseat.entity.Seat;
import com.libseat.entity.SeatArea;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import com.libseat.repository.TestcontainersConfig;
import com.libseat.repository.UserRepository;
import com.libseat.service.JwtService;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.docker.compose.enabled=false", "app.scheduling.enabled=false",
        "ai.timeout=1500ms", "ai.api-key=fixture-key", "logging.level.com.libseat=INFO"})
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class AiHttpIntegrationTest {
    @LocalServerPort int port;
    @Autowired UserRepository users;
    @Autowired JwtService jwt;
    @Autowired ObjectMapper json;
    @Autowired AiConversations conversations;
    @Autowired AiQueryTools queries;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("legacyFixtureTransaction") TransactionTemplate tx;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    final List<UUID> actionLibraries=new ArrayList<>();
    @MockitoBean AiGateway gateway;
    @MockitoBean KnowledgeService knowledge;
    final HttpClient client = HttpClient.newHttpClient();
    final List<User> createdUsers = new ArrayList<>();
    final List<UUID> createdConversations = new ArrayList<>();
    final AtomicBoolean cancelled = new AtomicBoolean();
    final java.util.concurrent.CountDownLatch providerCancelled = new java.util.concurrent.CountDownLatch(1);
    User owner;
    String token;

    @BeforeEach void setup() {
        owner = user(); token = jwt.generateAccessToken(owner);
        when(gateway.stream(any(AiGateway.Request.class))).thenAnswer(call -> {
            AiGateway.Request request = call.getArgument(0);
            List<AiGateway.Turn> turns = request.turns();
            if (turns.getLast().content().equals("knowledge")) {
                var evidence = new KnowledgeEvidence("available", "generation", List.of(new KnowledgeEvidence.Source(1,
                        "user-guide", "cancel-booking", "用户说明", "取消规则", "v1", "提前30分钟", "/ai/knowledge/user-guide/cancel-booking?version=v1", .9)));
                return Flux.just(new AiGateway.Chunk("", 0, 0, null, evidence), new AiGateway.Chunk("取消说明[1]", 10, 2));
            }
            if (turns.getLast().content().equals("cards")) {
                assertEquals(owner.getId(), request.owner());
                var result = new AiQueryResult(UUID.randomUUID(), "listLibraries", java.util.Map.of(),
                        java.time.OffsetDateTime.now(), com.libseat.dto.PageResult.of(List.of(), 0, 1, 20));
                return Flux.just(new AiGateway.Chunk("", 0, 0, result), new AiGateway.Chunk("查询完成", 10, 2));
            }
            if (turns.getLast().content().equals("stall")) return Flux.<AiGateway.Chunk>never().doOnCancel(() -> { cancelled.set(true); providerCancelled.countDown(); });
            if (turns.getLast().content().equals("tick")) return Flux.interval(Duration.ofMillis(100))
                    .map(i -> new AiGateway.Chunk("片段", 0, 0)).doOnCancel(() -> { cancelled.set(true); providerCancelled.countDown(); });
            if (turns.getLast().content().equals("fail")) return Flux.error(new IllegalStateException("provider secret must not escape"));
            return Flux.just(new AiGateway.Chunk("你好", 0, 0), new AiGateway.Chunk("，一起阅读。", 18, 6));
        });
    }

    @AfterEach void cleanup() {
        for (UUID id : createdConversations) {
            try { conversations.delete(owner.getId(), id); } catch (RuntimeException ignored) {}
        }
        tx.executeWithoutResult(status -> {
            for(User user:createdUsers) {
                for(String table:List.of("ai_actions","waitlists","notifications","reservations"))
                    jdbc.update("delete from "+table+" where "+(table.equals("ai_actions")?"owner_id":"user_id")+"=?",user.getId());
            }
            for(UUID library:actionLibraries){jdbc.update("delete from seats where library_id=?",library);jdbc.update("delete from libraries where library_id=?",library);}
        });
        users.deleteAll(createdUsers);
    }

    @Test void authenticationAndOwnershipAreEnforcedBeforeStreaming() throws Exception {
        assertEquals("A0100", body(send("GET", "/status", null, null)).path("code").asString());
        UUID id = create();
        String other = jwt.generateAccessToken(user());
        for (String method : List.of("GET", "DELETE")) {
            assertEquals("A0410", body(send(method, "/conversations/" + id, null, other)).path("code").asString());
        }
        var forbidden = send("POST", "/conversations/" + id + "/messages", "{\"message\":\"hello\"}", other);
        assertTrue(forbidden.headers().firstValue("content-type").orElse("").contains("application/json"));
        assertEquals("A0410", body(forbidden).path("code").asString());
        assertEquals("A0202", body(send("GET", "/status", null, jwt.generateRefreshToken(owner.getId()))).path("code").asString());
    }

    @Test void cardPreparationConfirmationTamperRejectionAndRecoveryUseRealBusinessDatabase() throws Exception {
        UUID conversation=create(); UUID seat=tx.execute(status -> {
            var library=new Library();library.setName("AI3-http-"+UUID.randomUUID());em.persist(library);actionLibraries.add(library.getId());
            var item=new Seat();item.setLibrary(library);item.setSeatNo("A01");item.setFloor((short)1);item.setArea(SeatArea.QUIET);item.setQrToken(UUID.randomUUID().toString());em.persist(item);em.flush();return item.getId();
        });
        var date=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(1);
        var query=new AiQueryTools.SeatQuery(null,date,java.time.LocalTime.of(14,0),java.time.LocalTime.of(16,0),null,null,null,null,null,1);
        // Pin this actual seat into a real query result, as a successful preceding chat turn would do.
        var libraryId=actionLibraries.getFirst();query=new AiQueryTools.SeatQuery(libraryId,date,query.startTime(),query.endTime(),null,null,null,null,null,1);
        var source=new AiQueryResult(UUID.randomUUID(),"searchAvailableSeats",query,java.time.OffsetDateTime.now(),queries.searchAvailableSeats(query));
        conversations.begin(owner.getId(),conversation,"查空位").complete("查询完成",List.of(source));
        String payload=json.writeValueAsString(java.util.Map.of("type","CREATE","sourceResultId",source.id(),"targetId",seat));
        assertEquals("A0100",body(send("POST","/conversations/"+conversation+"/actions",payload,null)).path("code").asString());
        String otherToken=jwt.generateAccessToken(user());
        assertEquals("A0410",body(send("POST","/conversations/"+conversation+"/actions",payload,otherToken)).path("code").asString());
        var prepared=body(send("POST","/conversations/"+conversation+"/actions",payload,token)).path("data");
        assertEquals("PENDING",prepared.path("status").asString());String id=prepared.path("id").asString();
        assertEquals(0L,jdbc.queryForObject("select count(*) from reservations where user_id=?",Long.class,owner.getId()));
        assertEquals("A0410",body(send("POST","/actions/"+id+"/confirm","{}",otherToken)).path("code").asString());
        assertEquals("A0400",body(send("POST","/actions/"+id+"/confirm","{\"seatId\":\""+UUID.randomUUID()+"\"}",token)).path("code").asString());
        conversations.delete(owner.getId(),conversation); // Simulate losing in-memory chat while retaining the durable operation.
        // Browser initialization reads the missing conversation before restoring its saved action ID.
        assertEquals("A0410",body(send("GET","/conversations/"+conversation,null,token)).path("code").asString());
        assertEquals("PENDING",body(send("GET","/actions/"+id,null,token)).path("data").path("status").asString());
        var confirmed=body(send("POST","/actions/"+id+"/confirm","{}",token)).path("data");
        assertEquals("SUCCEEDED",confirmed.path("status").asString());
        assertEquals(confirmed.path("result").path("id").asString(),body(send("POST","/actions/"+id+"/confirm","{}",token)).path("data").path("result").path("id").asString());
        assertEquals("SUCCEEDED",body(send("GET","/actions/"+id,null,token)).path("data").path("status").asString());
        assertEquals(1L,jdbc.queryForObject("select count(*) from reservations where user_id=?",Long.class,owner.getId()));
    }

    @Test void durableFailuresRenderInTheReadLanguageAndKeepLegacyFallback() throws Exception {
        UUID id=UUID.randomUUID();
        String error="{\"code\":\"B0202\",\"message\":\"original fallback\",\"reason\":\"RESERVATION_TOO_SHORT\",\"details\":{\"minMinutes\":30},\"templateId\":\"reservation.tooShort\",\"templateArgs\":[30]}";
        jdbc.update("insert into ai_actions(action_id,owner_id,conversation_id,source_request_id,source_result_id,action_type,status,administrator,target,target_hash,error,created_at,expires_at) values(?,?,?,?,?,'CREATE','FAILED',false,'null'::jsonb,?,?::jsonb,now(),now()+interval '5 minutes')",
            id,owner.getId(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"a".repeat(64),error);
        var englishRequest=HttpRequest.newBuilder(request("GET","/actions/"+id,null,token),(name,value)->true).header("Accept-Language","en-US").build();
        var english=body(client.send(englishRequest,HttpResponse.BodyHandlers.ofString())).path("data").path("error");
        assertTrue(english.path("message").asString().contains("30"));
        assertNotEquals("original fallback",english.path("message").asString());
        assertFalse(english.has("templateId"));
        assertEquals("RESERVATION_TOO_SHORT",english.path("reason").asString());
        assertEquals(json.readTree(error),json.readTree(jdbc.queryForObject("select error::text from ai_actions where action_id=?",String.class,id)));
        jdbc.update("update ai_actions set error=jsonb_set(error,'{templateArgs}','[]'::jsonb) where action_id=?",id);
        assertEquals("original fallback",body(client.send(englishRequest,HttpResponse.BodyHandlers.ofString())).path("data").path("error").path("message").asString());
        jdbc.update("update ai_actions set error=?::jsonb where action_id=?","{\"code\":\"A0400\",\"message\":\"legacy text\"}",id);
        assertEquals("legacy text",body(client.send(englishRequest,HttpResponse.BodyHandlers.ofString())).path("data").path("error").path("message").asString());
    }

    @Test void chineseStreamCompletesAndOnlySuccessfulTurnsEnterHistory() throws Exception {
        UUID id = create();
        var stream = send("POST", "/conversations/" + id + "/messages", "{\"message\":\"你好\"}", token);
        assertTrue(stream.headers().firstValue("content-type").orElse("").contains("text/event-stream"));
        assertTrue(stream.body().contains("event:start"));
        assertTrue(stream.body().contains("你好"));
        assertTrue(stream.body().contains("event:done"));
        assertTrue(stream.body().contains("\"usageKnown\":true"));
        var history = body(send("GET", "/conversations/" + id, null, token)).path("data").path("messages");
        assertEquals(2, history.size());
        assertEquals("你好，一起阅读。", history.get(1).path("content").asString());
        var failure = send("POST", "/conversations/" + id + "/messages", "{\"message\":\"fail\"}", token);
        assertTrue(failure.body().contains("event:error"));
        assertFalse(failure.body().contains("provider secret"));
        assertFalse(failure.body().contains("event:done"));
        assertEquals(2, body(send("GET", "/conversations/" + id, null, token)).path("data").path("messages").size());
    }

    @Test void asynchronousFailureUsesTheLanguageOfTheStreamRequest() throws Exception {
        UUID id = create();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/ai/conversations/" + id + "/messages"))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .header("Accept-Language", "en-GB")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"fail\"}")).build();
        var failure = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertTrue(failure.body().contains("event:error"));
        assertTrue(failure.body().contains("AI_GENERATION_FAILED"));
        assertTrue(failure.body().contains("The AI service is temporarily unavailable."));
    }

    @Test void trustedOwnerAndQueryCardsTravelThroughHttpAndRestoreFromHistory() throws Exception {
        UUID id = create();
        var stream = send("POST", "/conversations/" + id + "/messages", "{\"message\":\"cards\"}", token);
        assertTrue(stream.body().contains("event:tool_result"));
        assertTrue(stream.body().indexOf("event:tool_result") < stream.body().indexOf("event:delta"));
        assertTrue(stream.body().contains("event:done"));
        var history = body(send("GET", "/conversations/" + id, null, token)).path("data").path("messages");
        assertEquals("listLibraries", history.get(1).path("results").get(0).path("type").asString());
        assertEquals(0, history.get(1).path("results").get(0).path("data").path("total").asInt());
    }

    @Test void knowledgeEvidenceStreamsAndRestoresAlongsideMessages() throws Exception {
        UUID id = create();
        var stream = send("POST", "/conversations/" + id + "/messages", "{\"message\":\"knowledge\"}", token);
        assertTrue(stream.body().contains("event:knowledge_sources"));
        var messages = body(send("GET", "/conversations/" + id, null, token)).path("data").path("messages");
        assertEquals("v1", messages.get(1).path("knowledge").path("sources").get(0).path("version").asString());
    }

    @Test void sourceReadingUsesCurrentDatabaseRoleAndAnonymousRequestsAreRejected() throws Exception {
        String path = "/knowledge/sources/admin-guide/sections/manage-users?version=v1";
        when(knowledge.section("admin-guide", "manage-users", "v1", UserRole.STUDENT)).thenThrow(new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        when(knowledge.section("admin-guide", "manage-users", "v1", UserRole.ADMIN)).thenReturn(
                new KnowledgeStore.SectionView("admin-guide", "manage-users", "管理员说明", "恢复账号", "v1", "专用管理说明"));
        assertEquals("A0100", body(send("GET", path, null, null)).path("code").asString());
        assertEquals("A0410", body(send("GET", path, null, token)).path("code").asString());
        owner.setRole(UserRole.ADMIN); users.saveAndFlush(owner);
        assertEquals("专用管理说明", body(send("GET", path, null, token)).path("data").path("body").asString());
    }

    @Test void demotionInvalidatesExistingAdministratorConversation() throws Exception {
        owner.setRole(UserRole.ADMIN); users.saveAndFlush(owner);
        UUID id = create();
        owner.setRole(UserRole.STUDENT); users.saveAndFlush(owner);
        assertEquals("A0410", body(send("GET", "/conversations/" + id, null, token)).path("code").asString());
        assertEquals("A0410", body(send("POST", "/conversations/" + id + "/messages", "{\"message\":\"旧资料\"}", token)).path("code").asString());
    }

    @Test void totalDeadlineCancelsEvenAContinuouslyEmittingProvider() throws Exception {
        UUID id = create();
        long start = System.nanoTime();
        var response = send("POST", "/conversations/" + id + "/messages", "{\"message\":\"tick\"}", token);
        assertTrue(response.body().contains("event:delta"));
        assertTrue(response.body().contains("回答超时"));
        assertTrue(response.body().contains("AI_RESPONSE_TIMEOUT"));
        assertFalse(response.body().contains("event:done"));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 5);
        assertTrue(providerCancelled.await(2, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0, body(send("GET", "/conversations/" + id, null, token)).path("data").path("messages").size());
        assertTrue(send("POST", "/conversations/" + id + "/messages", "{\"message\":\"retry\"}", token).body().contains("event:done"));
    }

    @Test void explicitStopCancelsUpstreamAndReleasesUserSlot() throws Exception {
        UUID id = create();
        var request = request("POST", "/conversations/" + id + "/messages", "{\"message\":\"stall\"}", token);
        var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var reader = new BufferedReader(new InputStreamReader(response.body(), java.nio.charset.StandardCharsets.UTF_8))) {
            String line; String requestId = null;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("data:")) { requestId = json.readTree(line.substring(5)).path("requestId").asString(); break; }
            }
            assertNotNull(requestId);
            var rejected = body(send("POST", "/conversations/" + id + "/messages", "{\"message\":\"parallel\"}", token));
            assertEquals("C0002", rejected.path("code").asString());
            assertEquals("AI_OWNER_BUSY", rejected.path("reason").asString());
            assertEquals("00000", body(send("POST", "/conversations/" + id + "/cancel", "{\"requestId\":\"" + requestId + "\"}", token)).path("code").asString());
            assertTrue(cancelled.get());
        }
        assertTrue(send("POST", "/conversations/" + id + "/messages", "{\"message\":\"retry\"}", token).body().contains("event:done"));
    }

    @Test void blankAndOversizedInputAreJsonErrors() throws Exception {
        UUID id = create();
        for (String message : List.of(" ", "x".repeat(2001))) {
            assertEquals("A0400", body(send("POST", "/conversations/" + id + "/messages",
                    json.writeValueAsString(java.util.Map.of("message", message)), token)).path("code").asString());
        }
    }

    @Test void silentProviderAlsoTimesOutAndCancels() throws Exception {
        UUID id = create();
        var response = send("POST", "/conversations/" + id + "/messages", "{\"message\":\"stall\"}", token);
        assertTrue(response.body().contains("回答超时"));
        assertTrue(response.body().contains("AI_RESPONSE_TIMEOUT"));
        assertFalse(response.body().contains("event:done"));
        assertTrue(providerCancelled.await(2, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(0, body(send("GET", "/conversations/" + id, null, token)).path("data").path("messages").size());
    }

    private User user() {
        var user = new User(); String suffix = UUID.randomUUID().toString().substring(0, 12);
        user.setUserNo("AI" + suffix); user.setRealName("AI fixture"); user.setEmail(suffix + "@example.test");
        user.setPasswordHash("fixture-only"); user.setRole(UserRole.STUDENT); user.setStatus(UserStatus.ACTIVE);
        user = users.saveAndFlush(user); createdUsers.add(user); return user;
    }
    private UUID create() throws Exception {
        UUID id = UUID.fromString(body(send("POST", "/conversations", "{}", token)).path("data").path("id").asString());
        createdConversations.add(id); return id;
    }
    private HttpRequest request(String method, String path, String content, String bearer) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/ai" + path))
                .timeout(Duration.ofSeconds(8)).header("Content-Type", "application/json");
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        return builder.method(method, content == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(content)).build();
    }
    private HttpResponse<String> send(String method, String path, String content, String bearer) throws Exception {
        return client.send(request(method, path, content, bearer), HttpResponse.BodyHandlers.ofString());
    }
    private JsonNode body(HttpResponse<String> response) { return json.readTree(response.body()); }
}
