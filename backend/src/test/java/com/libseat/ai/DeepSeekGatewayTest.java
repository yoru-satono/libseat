package com.libseat.ai;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeepSeekGatewayTest {
    @Test void actualSpringAiClientStreamsChineseTextAndUsage() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var request = new AtomicReference<>("");
        server.createContext("/chat/completions", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            var payload = """
                    data: {"id":"fixture","object":"chat.completion.chunk","created":1,"model":"deepseek-flash","choices":[{"index":0,"delta":{"role":"assistant","content":"你好"}}]}

                    data: {"id":"fixture","object":"chat.completion.chunk","created":1,"model":"deepseek-flash","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":2,"total_tokens":12}}

                    data: [DONE]

                    """;
            exchange.getResponseBody().write(payload.getBytes(StandardCharsets.UTF_8)); exchange.close();
        });
        server.start();
        try {
            var gateway = gateway(server);
            var chunks = gateway.stream(List.of(new AiGateway.Turn("user", "你好"))).collectList().block(Duration.ofSeconds(10));
            assertNotNull(chunks);
            assertEquals("你好", chunks.stream().map(AiGateway.Chunk::text).collect(java.util.stream.Collectors.joining()));
            assertTrue(chunks.stream().anyMatch(chunk -> chunk.inputTokens() == 10 && chunk.outputTokens() == 2));
            assertTrue(request.get().contains("deepseek-flash"));
            assertTrue(request.get().contains("disabled"));
            assertTrue(request.get().contains("system"));
        } finally { server.stop(0); }
    }

    @Test void providerFailureDoesNotAutomaticallyRetry() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new AtomicInteger();
        server.createContext("/chat/completions", exchange -> {
            calls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(429, 0);
            exchange.getResponseBody().write("{\"error\":{\"message\":\"busy\"}}".getBytes(StandardCharsets.UTF_8)); exchange.close();
        });
        server.start();
        try {
            assertThrows(RuntimeException.class, () -> gateway(server).stream(List.of(new AiGateway.Turn("user", "hello")))
                    .collectList().block(Duration.ofSeconds(10)));
            assertEquals(1, calls.get());
        } finally { server.stop(0); }
    }

    private AiGateway gateway(HttpServer server) {
        var properties = new AiProperties(); properties.setApiKey("fixture-key");
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        return new AiConfig().aiGateway(new DeepSeekModelConfiguration().aiChatModel(properties));
    }
}
