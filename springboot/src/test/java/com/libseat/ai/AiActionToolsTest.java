package com.libseat.ai;

import com.libseat.ai.action.*;
import com.libseat.entity.UserRole;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiActionToolsTest {
    final UUID owner=UUID.randomUUID(), conversation=UUID.randomUUID(), requestId=UUID.randomUUID(), seat=UUID.randomUUID(), second=UUID.randomUUID();
    final AiActionService actions=mock(AiActionService.class);
    final AtomicBoolean active=new AtomicBoolean(true);
    final ObjectMapper json=new ObjectMapper();
    final AiQueryResult source=new AiQueryResult(UUID.randomUUID(),"searchAvailableSeats",Map.of("date","2026-11-27","startTime","14:00","endTime","16:00"),
            OffsetDateTime.now(),Map.of("items",List.of(Map.of("id",seat),Map.of("id",second))));
    final List<AiActionView> events=new ArrayList<>();
    AiToolExecution execution;
    List<ToolCallback> callbacks;
    ToolContext context;
    void setup(){
        var request=new AiGateway.Request(owner,List.of(new AiGateway.Turn("assistant","候选座位",List.of(source))),active::get,UserRole.STUDENT,conversation,requestId,List.of());
        execution=new AiToolExecution(request,() -> true,ignored -> {},Clock.systemUTC(),new SimpleMeterRegistry());
        callbacks=execution.callbacks(mock(AiQueryTools.class),actions,events::add);
        context=new ToolContext(Map.of(AiToolExecution.CONTEXT_KEY,execution));
        var pending=new AiActionView(UUID.randomUUID(),conversation,"CREATE","PENDING",null,Instant.now(),Instant.now().plusSeconds(300),null,null,null);
        when(actions.prepare(any(),any(),any(),any(),any(),any(),any())).thenReturn(pending);
        when(actions.get(any(),any())).thenReturn(pending);
    }
    ToolCallback prepare(){return callbacks.stream().filter(t -> t.getToolDefinition().name().equals("prepareReservation")).findFirst().orElseThrow();}
    String args(UUID result,UUID target){return json.writeValueAsString(Map.of("sourceResultId",result,"targetId",target));}
    @Test void onlyPrepareToolsAreRegisteredAndIdentityComesFromTrustedContext(){
        setup();
        assertThat(callbacks).extracting(t -> t.getToolDefinition().name()).contains("prepareReservation","prepareCancellation")
                .doesNotContain("confirm","createReservation","cancelReservation","confirmAction");
        var response=json.readTree(prepare().call(args(source.id(),seat),context));
        assertThat(response.path("status").asString()).isEqualTo("PENDING");assertThat(events).hasSize(1);
        verify(actions).prepare(eq(owner),eq(UserRole.STUDENT),eq(conversation),eq(requestId),eq(source.id()),
                eq(new AiActionSelection("CREATE",seat,null,LocalDate.of(2026,11,27),LocalTime.of(14,0),LocalTime.of(16,0))),any());
        verify(actions,never()).confirm(any(),any());
    }
    @Test void inventedReferencesAndInjectedUserArgumentsAreRejected(){
        setup();
        assertThat(json.readTree(prepare().call(args(UUID.randomUUID(),seat),context)).path("code").asString()).isEqualTo("A0400");
        String injected=json.writeValueAsString(Map.of("sourceResultId",source.id(),"targetId",seat,"userId",UUID.randomUUID()));
        assertThat(json.readTree(prepare().call(injected,context)).path("code").asString()).isEqualTo("A0400");
        assertThat(json.readTree(prepare().call(args(source.id(),UUID.randomUUID()),context)).path("code").asString()).isEqualTo("A0400");
        verify(actions,never()).prepare(any(),any(),any(),any(),any(),any(),any());
    }
    @Test void oneGenerationPreparesOneSelectionAndDuplicateCallsReuseIt(){
        setup(); var first=prepare().call(args(source.id(),seat),context);var repeat=prepare().call(args(source.id(),seat),context);
        assertThat(first).isEqualTo(repeat);
        assertThat(json.readTree(prepare().call(args(source.id(),second),context)).path("code").asString()).isEqualTo("A0400");
        verify(actions,times(1)).prepare(any(),any(),any(),any(),any(),any(),any());
    }
    @Test void stoppedGenerationAndMissingTrustedContextCannotPrepare(){
        setup();
        assertThatThrownBy(() -> prepare().call(args(source.id(),seat))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> prepare().call(args(source.id(),seat),new ToolContext(Map.of()))).isInstanceOf(IllegalStateException.class);
        active.set(false);
        assertThatThrownBy(() -> prepare().call(args(source.id(),seat),context)).isInstanceOf(java.util.concurrent.CancellationException.class);
        verify(actions,never()).prepare(any(),any(),any(),any(),any(),any(),any());
    }
    @Test void repeatedPreparationReadsReceiptAfterUserConfirmsDuringTheStream(){
        setup(); prepare().call(args(source.id(),seat),context);
        var pending=events.getFirst();
        when(actions.get(owner,pending.id())).thenReturn(new AiActionView(pending.id(),conversation,"CREATE","SUCCEEDED",null,
                pending.createdAt(),pending.expiresAt(),Instant.now(),null,null));
        assertThat(json.readTree(prepare().call(args(source.id(),seat),context)).path("status").asString()).isEqualTo("SUCCEEDED");
        verify(actions,never()).confirm(any(),any());
    }
}
