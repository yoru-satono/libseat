package com.libseat.ai;

import com.libseat.entity.User;
import com.libseat.entity.UserRole;
import com.libseat.entity.UserStatus;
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
import static org.mockito.ArgumentMatchers.any;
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
    @MockitoBean AiGateway gateway;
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

    @Test void totalDeadlineCancelsEvenAContinuouslyEmittingProvider() throws Exception {
        UUID id = create();
        long start = System.nanoTime();
        var response = send("POST", "/conversations/" + id + "/messages", "{\"message\":\"tick\"}", token);
        assertTrue(response.body().contains("event:delta"));
        assertTrue(response.body().contains("回答超时"));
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
            assertEquals("C0002", body(send("POST", "/conversations/" + id + "/messages", "{\"message\":\"parallel\"}", token)).path("code").asString());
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
