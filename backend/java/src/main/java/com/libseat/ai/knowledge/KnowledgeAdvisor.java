package com.libseat.ai.knowledge;

import com.libseat.common.Messages;

import com.libseat.ai.AiGateway;
import java.util.*;
import java.util.function.Consumer;
import org.springframework.ai.chat.client.*;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.*;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.*;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.ObjectMapper;

/** Runs outside the tool loop exactly once; ACL and evidence are never selected by the model. */
public final class KnowledgeAdvisor implements StreamAdvisor {
    private final KnowledgeService service;
    private final AiGateway.Request request;
    private final Consumer<KnowledgeEvidence> evidence;
    public KnowledgeAdvisor(KnowledgeService service, AiGateway.Request request, Consumer<KnowledgeEvidence> evidence) {
        this.service = service; this.request = request; this.evidence = evidence;
    }
    @Override public String getName() { return "libseatKnowledge"; }
    @Override public int getOrder() { return ToolCallingAdvisor.DEFAULT_ORDER - 100; }
    @Override public Flux<ChatClientResponse> adviseStream(ChatClientRequest input, StreamAdvisorChain chain) {
        var questions = request.turns().stream().filter(t -> t.role().equals("user")).map(AiGateway.Turn::content).toList();
        String combined = String.join("\n", questions.subList(Math.max(0, questions.size()-2), questions.size()));
        String query = combined.substring(Math.max(0, combined.length()-1500));
        return Mono.fromCallable(() -> java.util.Locale.US.equals(request.locale())
                ? service.search(query, request.userRole(), request.locale()) : service.search(query, request.userRole())).subscribeOn(Schedulers.boundedElastic())
                .timeout(service.timeout()).doOnError(service::failed).onErrorReturn(KnowledgeEvidence.unavailable()).flatMapMany(result -> {
                    if (!request.active().getAsBoolean()) return Flux.empty();
                    evidence.accept(result);
                    var messages = new ArrayList<>(input.prompt().getInstructions());
                    String context = new ObjectMapper().writeValueAsString(result);
                    messages.add(new SystemMessage(com.libseat.ai.AiText.prompt("knowledgeadvisor-prompt", request.locale()) + (request.purpose()==com.libseat.ai.AiConversations.Purpose.ANALYTICS
                            ? Messages.text(request.locale(), "knowledgeAdvisor.message") : "")
                            + "\n<knowledge_evidence>" + context + "</knowledge_evidence>"));
                    return chain.nextStream(new ChatClientRequest(new Prompt(messages, input.prompt().getOptions()), input.context()));
                });
    }
}
