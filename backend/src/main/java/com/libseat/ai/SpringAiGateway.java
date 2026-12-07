package com.libseat.ai;

import com.libseat.common.Messages;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import reactor.core.publisher.Flux;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import tools.jackson.databind.ObjectMapper;
import com.libseat.ai.knowledge.KnowledgeService;
import com.libseat.ai.knowledge.KnowledgeAdvisor;
import com.libseat.ai.action.AiActionService;

/** Spring AI text, read-only queries and action preparation, independent of the model provider. */
public final class SpringAiGateway implements AiGateway {
    private final ChatClient client;
    private final AiQueryTools tools;
    private final Clock clock;
    private final MeterRegistry meters;
    private final KnowledgeService knowledge;
    private final AiActionService actions;
    private final com.libseat.ai.analytics.AiAnalyticsTools analytics;

    public SpringAiGateway(ChatClient client) { this(client, null, Clock.system(java.time.ZoneId.of("Asia/Shanghai")), new SimpleMeterRegistry()); }
    public SpringAiGateway(ChatClient client, AiQueryTools tools, Clock clock, MeterRegistry meters) {
        this(client, tools, clock, meters, null);
    }
    public SpringAiGateway(ChatClient client, AiQueryTools tools, Clock clock, MeterRegistry meters, KnowledgeService knowledge) {
        this(client,tools,clock,meters,knowledge,null);
    }
    public SpringAiGateway(ChatClient client, AiQueryTools tools, Clock clock, MeterRegistry meters, KnowledgeService knowledge,AiActionService actions) {
        this(client,tools,clock,meters,knowledge,actions,null);
    }
    public SpringAiGateway(ChatClient client,AiQueryTools tools,Clock clock,MeterRegistry meters,KnowledgeService knowledge,AiActionService actions,com.libseat.ai.analytics.AiAnalyticsTools analytics) {
        this.client = client; this.tools = tools; this.clock = clock; this.meters = meters;
        this.knowledge = knowledge;
        this.actions=actions;
        this.analytics=analytics;
    }

    @Override
    public Flux<Chunk> stream(List<Turn> turns) {
        return stream(new Request(null, turns, () -> true));
    }

    @Override
    public Flux<Chunk> stream(Request request) {
        return Flux.create(sink -> Messages.withLocale(request.locale(), () -> {
            var execution = new AiToolExecution(request, () -> !sink.isCancelled(),
                    result -> sink.next(new Chunk("", 0, 0, result)), clock, meters);
            var json = new ObjectMapper();
            var messages = request.turns().stream().map(turn -> (Message) (turn.role().equals("user")
                    ? new UserMessage(turn.content()) : new AssistantMessage((turn.knowledge() == null ? turn.content()
                    : Messages.text("springAiGateway.message")) + (turn.results().isEmpty() ? ""
                    : Messages.text("springAiGateway.message2") + json.writeValueAsString(request.purpose()==AiConversations.Purpose.ANALYTICS
                            ? com.libseat.ai.analytics.AiAnalyticsTools.forModel(turn.results()) : turn.results()))))).toList();
            var spec = client.prompt().messages(messages).toolContext(Map.of(AiToolExecution.CONTEXT_KEY, execution))
                    .advisors(new StreamAdvisor() {
                        public String getName() { return "libseatModelBudget"; }
                        public int getOrder() { return ToolCallingAdvisor.DEFAULT_ORDER + 100; }
                        public Flux<ChatClientResponse> adviseStream(ChatClientRequest value, StreamAdvisorChain chain) {
                            return Flux.defer(() -> { execution.beforeModel(); return chain.nextStream(value); });
                        }
                    });
            if (knowledge != null) spec.advisors(new KnowledgeAdvisor(knowledge, request,
                    result -> sink.next(new Chunk("", 0, 0, null, result))));
            if(request.purpose()==AiConversations.Purpose.ANALYTICS) {
                if(analytics==null) {sink.error(new IllegalStateException("Analytics tools unavailable"));return;}
                spec.toolCallbacks(execution.analyticsCallbacks(analytics));
                spec.system(s -> s.text(Messages.text("springAiGateway.message3"))
                        .param("instructions",AiText.prompt(analytics.online()?"analytics-online-prompt":"analytics-prompt", request.locale())).param("now",OffsetDateTime.now(clock).toString()));
            } else if (tools != null) {
                spec.toolCallbacks(execution.callbacks(tools,actions,result -> sink.next(new Chunk("",0,0,null,null,result))));
                spec.system(s -> s.text(Messages.text("springAiGateway.message3"))
                        .param("instructions", AiText.prompt("system-prompt", request.locale())).param("now", OffsetDateTime.now(clock).toString()));
            } else if (java.util.Locale.US.equals(request.locale())) {
                spec.system(AiText.prompt("system-prompt", request.locale()));
            }
            if(!request.actions().isEmpty()) spec.messages(new org.springframework.ai.chat.messages.SystemMessage(
                    Messages.text("springAiGateway.message4")+json.writeValueAsString(request.actions())));
            var subscription = spec.stream().chatResponse().map(response -> {
                var usage = response.getMetadata().getUsage();
                String text = response.getResult() == null ? "" : response.getResult().getOutput().getText();
                return new Chunk(text == null ? "" : text,
                        usage == null ? 0 : tokens(usage.getPromptTokens()),
                        usage == null ? 0 : tokens(usage.getCompletionTokens()));
            }).subscribe(sink::next, sink::error, sink::complete);
            sink.onDispose(subscription);
        }));
    }

    private static int tokens(Integer value) { return value == null ? 0 : value; }
}
