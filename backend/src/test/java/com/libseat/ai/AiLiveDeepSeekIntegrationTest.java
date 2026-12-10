package com.libseat.ai;


import com.libseat.persistence.model.*;
import com.libseat.persistence.mapper.*;
import com.libseat.repository.FixtureRows;
import com.libseat.entity.UserRole;
import com.libseat.entity.UserStatus;
import com.libseat.repository.TestcontainersConfig;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in only: two billable calls through the real client, never a mock gateway. */
@EnabledIfEnvironmentVariable(named = "LIBSEAT_LIVE_AI_TEST", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.docker.compose.enabled=false", "app.scheduling.enabled=false", "ai.provider=deepseek",
        "ai.base-url=https://api.deepseek.com", "ai.max-output-tokens=128",
        "logging.level.com.libseat=INFO"})
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class AiLiveDeepSeekIntegrationTest {
    @Autowired FixtureRows rows;
    @LocalServerPort int port;
    @Autowired UserMapper users;
    @Autowired PasswordEncoder passwords;
    @Autowired AiService service;
    @Autowired AiProperties properties;
    @Autowired ChatModel model;
    @Autowired ObjectMapper json;
    final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    record Reply(String text, int deltaCount, long elapsedMs, JsonNode usage) {}

    @Test void realLoginAndTwoTurnStreamPreserveContextAndOwnership() throws Exception {
        assertTrue(service.enabled(), "Provide DEEPSEEK_API_KEY for the opt-in live test");
        var fixtures = new ArrayList<UserRow>();
        UUID conversation = null;
        UserRow owner = null;
        String ownerToken = null;
        var evidence = new LinkedHashMap<String, Object>();
        try {
            owner = createUser(fixtures);
            UserRow other = createUser(fixtures);
            ownerToken = login(owner);
            String otherToken = login(other);
            assertEquals("A0100", send("GET", "/ai/status", null, null).path("code").asString());
            assertTrue(send("GET", "/ai/status", null, ownerToken).path("data").path("enabled").asBoolean());
            var created = send("POST", "/ai/conversations", null, ownerToken);
            assertEquals("00000", created.path("code").asString());
            conversation = UUID.fromString(created.path("data").path("id").asString());
            assertEquals("A0410", send("GET", "/ai/conversations/" + conversation, null, otherToken).path("code").asString());

            String marker = "libseat-" + UUID.randomUUID().toString().substring(0, 8);
            Reply first = stream(conversation, "请记住这个测试标记：" + marker + "。只需回复：已记住。", ownerToken);
            Reply second = stream(conversation, "上一条消息让我记住的测试标记是什么？请只输出标记。", ownerToken);
            assertTrue(second.text().contains(marker), "Second reply must recall the preceding turn");
            var history = send("GET", "/ai/conversations/" + conversation, null, ownerToken).path("data").path("messages");
            assertEquals(4, history.size());
            assertEquals(first.text(), history.get(1).path("content").asString());
            assertEquals(second.text(), history.get(3).path("content").asString());
            assertTrue(first.usage().path("usageKnown").asBoolean(), "Provider token usage must reach done");
            assertTrue(second.usage().path("usageKnown").asBoolean(), "Provider token usage must reach done");

            evidence.put("model", model.getOptions().getModel());
            evidence.put("provider", properties.getBaseUrl());
            evidence.put("rounds", 2);
            evidence.put("first", Map.of("reply", first.text(), "deltaCount", first.deltaCount(),
                    "elapsedMs", first.elapsedMs(), "usage", first.usage()));
            evidence.put("second", Map.of("reply", second.text(), "deltaCount", second.deltaCount(),
                    "elapsedMs", second.elapsedMs(), "usage", second.usage()));
            evidence.put("historyMessages", history.size());
            evidence.put("anonymousRejected", true);
            evidence.put("crossUserRejected", true);
        } finally {
            if (conversation != null && owner != null) {
                service.delete(owner.getId(), conversation);
                if (ownerToken != null) assertEquals("A0410", send("GET", "/ai/conversations/" + conversation, null, ownerToken).path("code").asString());
            }
            fixtures.forEach(rows::delete);
        }
        evidence.put("cleanupCompleted", true);
        evidence.put("completedAt", java.time.Instant.now().toString());
        Files.writeString(Path.of("target", "ai0-live-evidence.json"), json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
    }

    private UserRow createUser(List<UserRow> accounts) {
        String suffix = UUID.randomUUID().toString().substring(0, 12);
        var user = new UserRow(); user.setUserNo("AI" + suffix); user.setRealName("AI live fixture");
        user.setEmail(suffix + "@example.test"); user.setPasswordHash(passwords.encode("Live-fixture-pass1!"));
        user.setRole(UserRole.STUDENT); user.setStatus(UserStatus.ACTIVE);
        user = rows.insert(user); accounts.add(user); return user;
    }

    private String login(UserRow user) throws Exception {
        var login = send("POST", "/auth/login", Map.of("userNo", user.getUserNo(), "password", "Live-fixture-pass1!"), null);
        assertEquals("00000", login.path("code").asString());
        return login.path("data").path("accessToken").asString();
    }

    private Reply stream(UUID conversation, String message, String token) throws Exception {
        long started = System.nanoTime();
        var response = client.send(request("POST", "/ai/conversations/" + conversation + "/messages",
                Map.of("message", message), token), HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("content-type").orElse("").contains("text/event-stream"));
        var text = new StringBuilder();
        int deltas = 0; boolean done = false, start = false;
        JsonNode usage = null;
        try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String event = "", line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("event:")) event = line.substring(6).trim();
                else if (line.startsWith("data:")) {
                    var payload = json.readTree(line.substring(5).trim());
                    switch (event) {
                        case "start" -> start = true;
                        case "delta" -> { text.append(payload.path("text").asString()); deltas++; }
                        case "done" -> { done = true; usage = payload; }
                        case "knowledge_sources" -> { /* additive AI2 evidence */ }
                        case "error" -> fail("Live AI stream failed: " + payload.path("code").asString() + " " + payload.path("message").asString());
                        default -> fail("Unexpected live SSE event");
                    }
                }
            }
        }
        assertTrue(start); assertTrue(done); assertTrue(deltas > 0); assertFalse(text.toString().isBlank());
        return new Reply(text.toString(), deltas, Duration.ofNanos(System.nanoTime() - started).toMillis(), usage);
    }

    private HttpRequest request(String method, String path, Object payload, String token) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path))
                .timeout(Duration.ofSeconds(75)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return builder.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
    }

    private JsonNode send(String method, String path, Object payload, String token) throws Exception {
        var response = client.send(request(method, path, payload, token), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return json.readTree(response.body());
    }
}
