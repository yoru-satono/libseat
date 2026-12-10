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

/** Billable, synthetic data only, isolated Testcontainers database; never part of normal test runs. */
@EnabledIfEnvironmentVariable(named = "LIBSEAT_LIVE_AI1_TEST", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.docker.compose.enabled=false", "app.scheduling.enabled=false", "ai.provider=deepseek", "ai.max-output-tokens=512",
        "ai.base-url=https://api.deepseek.com", "logging.level.com.libseat=INFO"})
@ActiveProfiles("test") @Import(TestcontainersConfig.class)
class AiLiveBusinessIntegrationTest {
    @Autowired FixtureRows fixtures;
    @LocalServerPort int port;

    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwords;
    @Autowired Clock clock;
    @Autowired AiService service;
    @Autowired ObjectMapper json;
    final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    record Fixture(UUID owner, String userNo, UUID library, String libraryName, UUID freeSeat, UUID reservation, LocalDate date) {}
    record Reply(String text, List<JsonNode> results, JsonNode usage, long elapsedMs) {}

    @Test void realModelQueriesSeatsReservationsFollowUpRulesAndWaitlists() throws Exception {
        assertThat(service.enabled()).isTrue();
        Fixture fixture = transactions.execute(status -> fixtures());
        UUID conversation = null;
        var evidence = new LinkedHashMap<String, Object>();
        try {
            String token = send("POST", "/auth/login", Map.of("userNo", fixture.userNo(), "password", "AI1-fixture-pass1!"), null)
                    .path("data").path("accessToken").asString();
            conversation = UUID.fromString(send("POST", "/ai/conversations", null, token).path("data").path("id").asString());
            Reply seats = stream(conversation, "帮我查明天14点到16点，" + fixture.libraryName() + "安静区有电源的空位。", token);
            var seatResult = result(seats, "searchAvailableSeats");
            assertThat(seatResult.path("query").path("date").asString()).isEqualTo(fixture.date().toString());
            assertThat(seatResult.path("data").path("items")).hasSize(1);
            assertThat(seatResult.path("data").path("items").get(0).path("id").asString()).isEqualTo(fixture.freeSeat().toString());
            Reply reservations = stream(conversation, "查询我的预约。", token);
            var reservationResult = result(reservations, "listMyReservations");
            assertThat(reservationResult.path("data").path("items").get(0).path("id").asString()).isEqualTo(fixture.reservation().toString());
            Reply detail = stream(conversation, "刚才那条预约现在可以取消吗？请重新查询该预约详情确认。", token);
            assertThat(result(detail, "getMyReservation").path("data").path("canCancel").asBoolean()).isTrue();
            Reply extra = stream(conversation, "再查我的候补，并查询" + fixture.libraryName() + "的有效规则。", token);
            assertThat(result(extra, "listMyWaitlists").path("data").path("items")).hasSize(1);
            assertThat(result(extra, "getEffectiveRules").path("data").path("source").asString()).isEqualTo("LIBRARY");
            var history = send("GET", "/ai/conversations/" + conversation, null, token).path("data").path("messages");
            assertThat(history).hasSize(8);
            assertThat(history.get(1).path("results")).isNotEmpty();
            evidence.put("turns", List.of(seats, reservations, detail, extra));
            evidence.put("relativeDateCorrect", true); evidence.put("followUpRequeried", true);
            evidence.put("historyMessages", history.size());
            evidence.put("completedAt", Instant.now().toString());
        } finally {
            if (conversation != null) service.delete(fixture.owner(), conversation);
            transactions.executeWithoutResult(status -> {
                jdbc.update("delete from waitlists where user_id=?", fixture.owner());
                jdbc.update("delete from reservations where user_id=?", fixture.owner());
                jdbc.update("delete from system_rules where library_id=?", fixture.library());
                jdbc.update("delete from seats where library_id=?", fixture.library());
                jdbc.update("delete from libraries where library_id=?", fixture.library());
                jdbc.update("delete from users where user_id=?", fixture.owner());
            });
        }
        evidence.put("cleanupCompleted", true);
        Files.writeString(Path.of("target/ai1-live-evidence.json"), json.writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
    }

    JsonNode result(Reply reply, String type) {
        return reply.results().stream().filter(r -> r.path("type").asString().equals(type)).findFirst()
                .orElseThrow(() -> new AssertionError("Expected tool result: " + type));
    }
    Fixture fixtures() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var user = new UserRow(); user.setUserNo("AI1" + suffix); user.setRealName("验收读者"); user.setEmail(suffix + "@example.test");
        user.setPasswordHash(passwords.encode("AI1-fixture-pass1!")); user.setRole(UserRole.STUDENT); user.setStatus(UserStatus.ACTIVE); fixtures.insert(user);
        var library = new LibraryRow(); library.setName("AI1验收馆" + suffix); library.setAddress("测试地址"); fixtures.insert(library);
        var free = seat(library, "B1-Q-001"); var occupied = seat(library, "0-Q-001");
        LocalDate date = LocalDate.now(clock).plusDays(1);
        var reservation = new ReservationRow(); reservation.setUserId(user.getId()); reservation.setSeatId(occupied.getId()); reservation.setDate(date);
        reservation.setStartTime(LocalTime.of(14, 0)); reservation.setEndTime(LocalTime.of(16, 0)); fixtures.insert(reservation);
        var rules = new SystemRulesRow(); rules.setLibraryId(library.getId()); fixtures.insert(rules);
        var waitlist = new WaitlistRow(); waitlist.setUserId(user.getId()); waitlist.setSeatId(occupied.getId()); waitlist.setDate(date);
        waitlist.setStartTime(LocalTime.of(14, 0)); waitlist.setEndTime(LocalTime.of(16, 0));
        waitlist.setExpiresAt(date.atTime(15, 30).atZone(clock.getZone()).toOffsetDateTime()); fixtures.insert(waitlist);
        return new Fixture(user.getId(), user.getUserNo(), library.getId(), library.getName(), free.getId(), reservation.getId(), date);
    }
    SeatRow seat(LibraryRow library, String number) {
        var seat = new SeatRow(); seat.setLibraryId(library.getId()); seat.setSeatNo(number); seat.setFloor(number.startsWith("B") ? (short)-1 : (short)0);
        seat.setArea(SeatArea.QUIET); seat.setHasPower(true); seat.setQrToken(UUID.randomUUID().toString()); fixtures.insert(seat); return seat;
    }
    Reply stream(UUID conversation, String message, String token) throws Exception {
        long started = System.nanoTime();
        var response = client.send(request("POST", "/ai/conversations/" + conversation + "/messages", Map.of("message", message), token), HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.headers().firstValue("content-type").orElse("")).contains("text/event-stream");
        String event = ""; var text = new StringBuilder(); var results = new ArrayList<JsonNode>(); JsonNode usage = null;
        try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("event:")) event = line.substring(6).trim();
                else if (line.startsWith("data:")) {
                    var payload = json.readTree(line.substring(5).trim());
                    switch (event) {
                        case "delta" -> text.append(payload.path("text").asString());
                        case "tool_result" -> results.add(payload);
                        case "done" -> usage = payload;
                        case "error" -> throw new AssertionError("AI1 live stream failed: " + payload.path("message").asString());
                        default -> { }
                    }
                }
            }
        }
        assertThat(usage).isNotNull(); assertThat(usage.path("usageKnown").asBoolean()).isTrue();
        assertThat(text).isNotEmpty();
        return new Reply(text.toString(), results, usage, Duration.ofNanos(System.nanoTime() - started).toMillis());
    }
    HttpRequest request(String method, String path, Object payload, String token) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path)).timeout(Duration.ofSeconds(75))
                .header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return builder.method(method, payload == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
    }
    JsonNode send(String method, String path, Object payload, String token) throws Exception {
        return json.readTree(client.send(request(method, path, payload, token), HttpResponse.BodyHandlers.ofString()).body());
    }
}
