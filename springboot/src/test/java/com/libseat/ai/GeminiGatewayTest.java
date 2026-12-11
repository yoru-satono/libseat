package com.libseat.ai;

import com.libseat.dto.PageResult;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class GeminiGatewayTest {
    final ObjectMapper json=new ObjectMapper();
    String response(String parts,int input,int output,int thinking){return "data: "+json.writeValueAsString(Map.of("modelVersion","gemini-3.5-flash-lite","candidates",List.of(Map.of("index",0,"finishReason","STOP","content",Map.of("role","model","parts",json.readTree(parts)))),"usageMetadata",Map.of("promptTokenCount",input,"candidatesTokenCount",output,"thoughtsTokenCount",thinking,"totalTokenCount",input+output+thinking)))+"\n\n";}
    ChatModel model(HttpServer server){var properties=new AiProperties();properties.getGemini().setApiKey("gemini-fixture");properties.getGemini().setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());return new GeminiModelConfiguration().aiChatModel(properties);}
    void close(ChatModel model)throws Exception{if(model instanceof GeminiChatModel gemini)gemini.destroy();}
    @Test void nativeStreamingHidesThoughtsAndCountsBillableOutput()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var captured=new AtomicReference<JsonNode>();var key=new AtomicReference<String>();
        server.createContext("/",exchange -> {
            assertThat(exchange.getRequestURI().getPath()).endsWith("/models/gemini-3.5-flash-lite:streamGenerateContent");key.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            captured.set(json.readTree(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
            exchange.getResponseHeaders().set("Content-Type","text/event-stream");exchange.sendResponseHeaders(200,0);
            String body=response("[{\"text\":\"内部思考不得显示\",\"thought\":true}]",0,0,0)+response("[{\"text\":\"你好\"},{\"text\":\"，世界\"}]",10,2,3);
            exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));exchange.close();
        });server.start();ChatModel model=model(server);
        try{
            var chunks=new SpringAiGateway(ChatClient.builder(model).defaultSystem("系统指令").build()).stream(List.of(new AiGateway.Turn("user","你好"))).collectList().block(Duration.ofSeconds(10));
            assertThat(chunks.stream().map(AiGateway.Chunk::text).collect(java.util.stream.Collectors.joining())).isEqualTo("你好，世界");
            assertThat(chunks.getLast().inputTokens()).isEqualTo(10);assertThat(chunks.getLast().outputTokens()).isEqualTo(5);assertThat(key.get()).isEqualTo("gemini-fixture");
            var config=captured.get().path("generationConfig");java.nio.file.Files.writeString(java.nio.file.Path.of("target/gemini-native-request.json"),captured.get().toPrettyString());assertThat(config.path("thinkingConfig").path("thinkingLevel").asString()).isEqualTo("MINIMAL");
            assertThat(config.has("temperature")).isFalse();assertThat(config.has("topP")).isFalse();assertThat(config.has("topK")).isFalse();assertThat(config.has("candidateCount")).isFalse();
            assertThat(captured.get().path("systemInstruction").toString()).contains("系统指令");
        }finally{close(model);server.stop(0);}
    }
    @Test void parallelAndSequentialToolsKeepSignaturesTrustedOwnerAndRoundUsage()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var requests=new CopyOnWriteArrayList<JsonNode>();var calls=new AtomicInteger();
        server.createContext("/",exchange -> {
            requests.add(json.readTree(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));int round=calls.incrementAndGet();
            String body=switch(round){
                case 1 -> response("[{\"text\":\"秘密思考\",\"thought\":true},{\"functionCall\":{\"id\":\"c1\",\"name\":\"listMyReservations\",\"args\":{}},\"thoughtSignature\":\"c2lnLTE=\"},{\"functionCall\":{\"id\":\"c2\",\"name\":\"listMyWaitlists\",\"args\":{}},\"thoughtSignature\":\"c2lnLTI=\"}]",10,2,3);
                case 2 -> response("[{\"functionCall\":{\"id\":\"c3\",\"name\":\"listMyReservations\",\"args\":{}},\"thoughtSignature\":\"c2lnLTM=\"}]",20,3,4);
                default -> response("[{\"text\":\"本人没有预约或候补\"}]",30,5,6);
            };
            exchange.getResponseHeaders().set("Content-Type","text/event-stream");exchange.sendResponseHeaders(200,0);exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));exchange.close();
        });server.start();ChatModel model=model(server);var tools=mock(AiQueryTools.class);UUID owner=UUID.randomUUID();
        when(tools.listMyReservations(eq(owner),any())).thenReturn(PageResult.of(List.of(),0,1,10));when(tools.listMyWaitlists(eq(owner),any())).thenReturn(PageResult.of(List.of(),0,1,10));
        try{
            var gateway=new SpringAiGateway(ChatClient.builder(model).build(),tools,Clock.systemUTC(),new SimpleMeterRegistry());
            var chunks=gateway.stream(new AiGateway.Request(owner,List.of(new AiGateway.Turn("user","查本人预约和候补")),() -> true)).collectList().block(Duration.ofSeconds(15));
            assertThat(chunks).filteredOn(c -> c.result()!=null).hasSize(3);assertThat(chunks.getLast().inputTokens()).isEqualTo(60);assertThat(chunks.getLast().outputTokens()).isEqualTo(23);
            assertThat(chunks.stream().map(AiGateway.Chunk::text).collect(java.util.stream.Collectors.joining())).isEqualTo("本人没有预约或候补");
            assertThat(requests).hasSize(3);assertThat(requests.get(1).toString()).contains("c2lnLTE=","c2lnLTI=","functionResponse").doesNotContain("秘密思考");
            assertThat(requests.get(2).toString()).contains("c2lnLTM=");verify(tools,times(2)).listMyReservations(eq(owner),any());verify(tools).listMyWaitlists(eq(owner),any());
        }finally{close(model);server.stop(0);}
    }
    @Test void synchronousNativeCallAlsoHidesThoughtParts()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",exchange -> {exchange.getRequestBody().readAllBytes();exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,0);String body=response("[{\"text\":\"内部思考\",\"thought\":true},{\"text\":\"最终回答\"}]",10,2,3).substring(6).strip();exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));exchange.close();});server.start();ChatModel model=model(server);
        try{var answer=model.call(new Prompt(new UserMessage("你好")));assertThat(answer.getResult().getOutput().getText()).isEqualTo("最终回答");assertThat(answer.getMetadata().getUsage().getCompletionTokens()).isEqualTo(5);}finally{close(model);server.stop(0);}
    }
    @Test void multipleSystemMessagesAreMergedInOrderForSynchronousAndStreamingCalls()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var requests=new CopyOnWriteArrayList<JsonNode>();
        server.createContext("/",exchange -> {
            requests.add(json.readTree(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8)));
            boolean streaming=exchange.getRequestURI().getPath().endsWith(":streamGenerateContent");
            String frame=response("[{\"text\":\"回答\"}]",10,2,0);
            String body=streaming?frame:frame.substring(6).strip();
            exchange.getResponseHeaders().set("Content-Type",streaming?"text/event-stream":"application/json");
            exchange.sendResponseHeaders(200,0);exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));exchange.close();
        });server.start();ChatModel model=model(server);
        try{
            var prompt=new Prompt(List.of(new org.springframework.ai.chat.messages.SystemMessage("业务权限"),
                    new UserMessage("上一问"),new org.springframework.ai.chat.messages.AssistantMessage("上一答"),
                    new org.springframework.ai.chat.messages.SystemMessage("服务端操作回执"),new UserMessage("本轮问题"),
                    new org.springframework.ai.chat.messages.SystemMessage("知识检索证据")));
            assertThat(model.call(prompt).getResult().getOutput().getText()).isEqualTo("回答");
            assertThat(model.stream(prompt).collectList().block(Duration.ofSeconds(5))).isNotEmpty();
            assertThat(requests).hasSize(2);
            for(var request:requests){
                assertThat(request.path("systemInstruction").path("parts").get(0).path("text").asString())
                        .isEqualTo("业务权限\n\n服务端操作回执\n\n知识检索证据");
                var contents=request.path("contents");assertThat(contents.size()).isEqualTo(3);
                assertThat(contents.get(0).path("role").asString()).isEqualTo("user");
                assertThat(contents.get(1).path("role").asString()).isEqualTo("model");
                assertThat(contents.get(2).path("parts").get(0).path("text").asString()).isEqualTo("本轮问题");
            }
        }finally{close(model);server.stop(0);}
    }
    @Test void sendsEnglishInstructionsAndToolDescriptionsForAnEnglishTurn() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var captured = new AtomicReference<JsonNode>();
        server.createContext("/", exchange -> {
            captured.set(json.readTree(exchange.getRequestBody().readAllBytes()));
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(response("[{\"text\":\"There are no reservations.\"}]", 10, 2, 0)
                    .getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.start();
        ChatModel model = model(server);
        try {
            var gateway = new SpringAiGateway(ChatClient.builder(model).defaultSystem(AiConfig.SYSTEM_PROMPT).build(),
                    mock(AiQueryTools.class), Clock.systemUTC(), new SimpleMeterRegistry());
            var request = new AiGateway.Request(UUID.randomUUID(), List.of(new AiGateway.Turn("user", "List my reservations")),
                    () -> true, com.libseat.entity.UserRole.STUDENT, null, null, List.of(),
                    AiConversations.Purpose.PERSONAL, Locale.US);
            assertThat(gateway.stream(request).collectList().block(Duration.ofSeconds(10))).isNotEmpty();
            assertThat(captured.get().path("systemInstruction").toString())
                    .contains("Reply in English", "Only the user can execute", "Current business time")
                    .doesNotContain("中文业务查询助手");
            assertThat(captured.get().path("tools").toString())
                    .contains("listMyReservations", "List the signed-in user's reservations");
        } finally {
            close(model);
            server.stop(0);
        }
    }

    @Test void native429And503DoNotRetryAtEitherLayer()throws Exception{
        for(int code:new int[]{429,503}){
            var calls=new AtomicInteger();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange -> {calls.incrementAndGet();exchange.getRequestBody().readAllBytes();exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(code,0);exchange.getResponseBody().write(("{\"error\":{\"code\":"+code+",\"message\":\"fixture\",\"status\":\"UNAVAILABLE\"}}").getBytes(StandardCharsets.UTF_8));exchange.close();});server.start();ChatModel model=model(server);
            try{assertThatThrownBy(() -> model.stream(new Prompt("hello")).collectList().block(Duration.ofSeconds(8))).isInstanceOf(RuntimeException.class);assertThat(calls.get()).isEqualTo(1);}finally{close(model);server.stop(0);}
        }
    }
    @Test void cancellationStopsFurtherChunksAndModelRounds()throws Exception{
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var calls=new AtomicInteger();
        server.createContext("/",exchange -> {
            calls.incrementAndGet();exchange.getRequestBody().readAllBytes();exchange.getResponseHeaders().set("Content-Type","text/event-stream");exchange.sendResponseHeaders(200,0);
            try {exchange.getResponseBody().write(response("[{\"text\":\"第一段\"}]",1,1,0).getBytes(StandardCharsets.UTF_8));exchange.getResponseBody().flush();
                Thread.sleep(150);exchange.getResponseBody().write(response("[{\"functionCall\":{\"name\":\"listMyReservations\",\"args\":{}}}]",1,1,0).getBytes(StandardCharsets.UTF_8));
            }catch(java.io.IOException disconnected){}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}finally{exchange.close();}
        });server.start();ChatModel model=model(server);var tools=mock(AiQueryTools.class);
        try{
            var gateway=new SpringAiGateway(ChatClient.builder(model).build(),tools,Clock.systemUTC(),new SimpleMeterRegistry());
            var result=gateway.stream(new AiGateway.Request(UUID.randomUUID(),List.of(new AiGateway.Turn("user","hello")),() -> true)).take(1).collectList().block(Duration.ofSeconds(5));
            assertThat(result).hasSize(1);assertThat(calls.get()).isEqualTo(1);verifyNoInteractions(tools);
        }finally{close(model);server.stop(0);}
    }
    @Test void repeatedCumulativeFramesAreNotCountedTwiceAndMissingUsageRemainsUnknown()throws Exception{
        for(boolean known:new boolean[]{true,false}){
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange -> {
                exchange.getRequestBody().readAllBytes();exchange.getResponseHeaders().set("Content-Type","text/event-stream");exchange.sendResponseHeaders(200,0);
                String frame=response("[{\"text\":\"文本\"}]",10,2,3);
                if(!known){var tree=(tools.jackson.databind.node.ObjectNode)json.readTree(frame.substring(6).strip());tree.remove("usageMetadata");frame="data: "+json.writeValueAsString(tree)+"\n\n";}
                exchange.getResponseBody().write((frame+frame).getBytes(StandardCharsets.UTF_8));exchange.close();
            });server.start();ChatModel model=model(server);
            try{var chunks=new SpringAiGateway(ChatClient.builder(model).build()).stream(List.of(new AiGateway.Turn("user","hello"))).collectList().block(Duration.ofSeconds(5));
                assertThat(chunks.getLast().inputTokens()).isEqualTo(known?10:0);assertThat(chunks.getLast().outputTokens()).isEqualTo(known?5:0);
            }finally{close(model);server.stop(0);}
        }
    }
}
