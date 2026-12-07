package com.libseat.ai;

import com.libseat.common.Messages;

import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
import com.libseat.ai.action.*;
import com.libseat.ai.analytics.AiAnalyticsTools;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.*;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.util.json.schema.JsonSchemaGenerator;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Per-answer state; never shared between users or subscriptions. */
final class AiToolExecution {
    static final String CONTEXT_KEY = "libseat.execution";
    private final AiGateway.Request request;
    private final BooleanSupplier subscribed;
    private final Consumer<AiQueryResult> results;
    private final Clock clock;
    private final MeterRegistry meters;
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger rounds = new AtomicInteger();
    private final Map<UUID,AiQueryResult> references = new HashMap<>();
    private Consumer<AiActionView> proposed = ignored -> {};
    private AiActionSelection prepared;
    private AiActionView preparedView;
    record PrepareQuery(UUID sourceResultId, UUID targetId) {}

    AiToolExecution(AiGateway.Request request, BooleanSupplier subscribed, Consumer<AiQueryResult> results,
            Clock clock, MeterRegistry meters) {
        this.request = request; this.subscribed = subscribed; this.results = results;
        this.clock = clock; this.meters = meters;
        request.turns().forEach(t -> t.results().forEach(r -> references.put(r.id(),r)));
    }
    void checkActive() {
        if (!request.active().getAsBoolean() || !subscribed.getAsBoolean()) throw new CancellationException("Answer stopped");
    }
    void beforeModel() {
        checkActive();
        if (rounds.incrementAndGet() > 6) throw new IllegalStateException("Model round limit exceeded");
        meters.counter("libseat.ai.model.calls").increment();
    }
    List<ToolCallback> callbacks(AiQueryTools tools) {
        return List.of(
            callback("listLibraries", com.libseat.ai.AiText.tool("listLibraries"), AiQueryTools.LibrariesQuery.class, Set.of(), tools::listLibraries),
            callback("searchAvailableSeats", com.libseat.ai.AiText.tool("searchAvailableSeats"), AiQueryTools.SeatQuery.class, Set.of("date", "startTime", "endTime"), tools::searchAvailableSeats),
            callback("getEffectiveRules", com.libseat.ai.AiText.tool("getEffectiveRules"), AiQueryTools.RulesQuery.class, Set.of(), tools::getEffectiveRules),
            callback("listMyReservations", com.libseat.ai.AiText.tool("listMyReservations"), AiQueryTools.ReservationsQuery.class, Set.of(), q -> tools.listMyReservations(owner(), q)),
            callback("getMyReservation", com.libseat.ai.AiText.tool("getMyReservation"), AiQueryTools.ReservationQuery.class, Set.of("reservationId"), q -> tools.getMyReservation(owner(), q)),
            callback("listMyWaitlists", com.libseat.ai.AiText.tool("listMyWaitlists"), AiQueryTools.WaitlistsQuery.class, Set.of(), q -> tools.listMyWaitlists(owner(), q)));
    }
    List<ToolCallback> analyticsCallbacks(AiAnalyticsTools tools) {
        if(request.purpose()!=AiConversations.Purpose.ANALYTICS || request.userRole()!=com.libseat.entity.UserRole.ADMIN) return List.of();
        boolean live=tools.online();
        var callbacks=new ArrayList<ToolCallback>(List.of(
            callback("getAnalyticsFilters",com.libseat.ai.AiText.tool("getAnalyticsFilters"),AiAnalyticsTools.Filters.class,Set.of(),q -> tools.filters(owner(),q)),
            callback("queryMetrics",com.libseat.ai.AiText.tool("queryMetrics"),AiAnalyticsTools.Query.class,Set.of(),q -> tools.query(owner(),q)),
            callback("comparePeriods",com.libseat.ai.AiText.tool("comparePeriods"),AiAnalyticsTools.Comparison.class,Set.of(),q -> tools.compare(owner(),q)),
            live?callback("getAnalyticsStatus",com.libseat.ai.AiText.tool("getAnalyticsStatus"),AiAnalyticsTools.Status.class,Set.of(),q -> tools.status(owner(),q)):callback("getPublicationStatus",com.libseat.ai.AiText.tool("getPublicationStatus"),AiAnalyticsTools.Publication.class,Set.of(),q -> tools.publication(owner(),q))));
        if(live)callbacks.add(callback("getWaitlistProcess",com.libseat.ai.AiText.tool("getWaitlistProcess"),AiAnalyticsTools.ProcessQuery.class,Set.of(),q -> tools.waitlistProcess(owner(),q)));
        if(live)callbacks.add(callback("queryTrends",com.libseat.ai.AiText.tool("queryTrends"),AiAnalyticsTools.TrendQuery.class,Set.of(),q -> tools.trends(owner(),q)));
        return List.copyOf(callbacks);
    }
    List<ToolCallback> callbacks(AiQueryTools tools,AiActionService actions,Consumer<AiActionView> proposed) {
        this.proposed=proposed;
        var callbacks=new ArrayList<>(callbacks(tools));
        if(actions!=null && request.conversationId()!=null) {
            callbacks.add(callback("prepareReservation",com.libseat.ai.AiText.tool("prepareReservation"),PrepareQuery.class,Set.of("sourceResultId","targetId"),q -> prepare(actions,"CREATE",q)));
            callbacks.add(callback("prepareCancellation",com.libseat.ai.AiText.tool("prepareCancellation"),PrepareQuery.class,Set.of("sourceResultId","targetId"),q -> prepare(actions,"CANCEL",q)));
        }
        return callbacks;
    }
    private AiActionView prepare(AiActionService actions,String type,PrepareQuery query) {
        var source=references.get(query.sourceResultId());
        if(source==null) throw new BusinessException(ErrorCode.PARAM_INVALID,Messages.message("aiToolExecution.message"));
        var selection=AiActionSelection.resolve(type,source,query.targetId());
        if(prepared!=null) {
            if(prepared.equals(selection)) return actions.get(owner(),preparedView.id());
            throw new BusinessException(ErrorCode.PARAM_INVALID,Messages.message("aiToolExecution.message2"));
        }
        preparedView=actions.prepare(owner(),request.userRole(),request.conversationId(),request.requestId(),source.id(),selection,
                () -> request.active().getAsBoolean() && subscribed.getAsBoolean());
        prepared=selection;
        return preparedView;
    }
    private UUID owner() {
        if (request.owner() == null) throw new BusinessException(ErrorCode.NOT_LOGGED_IN);
        return request.owner();
    }
    private <Q> ToolCallback callback(String name, String description, Class<Q> type, Set<String> required, Function<Q, Object> action) {
        var schema = (ObjectNode) json.readTree(JsonSchemaGenerator.generateForType(type));
        schema.set("required", json.valueToTree(required.stream().sorted().toList()));
        schema.put("additionalProperties", false);
        var definition = ToolDefinition.builder().name(name).description(description).inputSchema(json.writeValueAsString(schema)).build();
        var fields = Arrays.stream(type.getRecordComponents()).map(c -> c.getName()).collect(java.util.stream.Collectors.toSet());
        return new ToolCallback() {
            @Override public ToolDefinition getToolDefinition() { return definition; }
            @Override public String call(String input) { throw new IllegalStateException("Trusted context is required"); }
            @Override public String call(String input, ToolContext context) {
                return Messages.withLocale(request.locale(), () -> execute(input, context));
            }
            private String execute(String input, ToolContext context) {
                checkActive();
                if (context == null || context.getContext().get(CONTEXT_KEY) != AiToolExecution.this)
                    throw new IllegalStateException("Untrusted tool context");
                if (calls.incrementAndGet() > 8) throw new IllegalStateException("Tool call limit exceeded");
                long started = System.nanoTime();
                String outcome = "failed";
                try {
                    Q query;
                    try {
                        var tree = json.readTree(input);
                        if (!tree.isObject() || tree.propertyStream().anyMatch(e -> !fields.contains(e.getKey()))
                                || required.stream().anyMatch(key -> tree.path(key).isMissingNode() || tree.path(key).isNull()))
                            throw new IllegalArgumentException();
                        query = json.readValue(input, type);
                    } catch (RuntimeException invalid) {
                        outcome = "invalid";
                        return json.writeValueAsString(Map.of("code", "A0400", "message", Messages.text("aiToolExecution.message3")));
                    }
                    Object data = action.apply(query);
                    checkActive();
                    if(data instanceof AiActionView view) {
                        proposed.accept(view); outcome="success"; return json.writeValueAsString(view);
                    }
                    var queriedAt=OffsetDateTime.now(clock);
                    if(request.purpose()==AiConversations.Purpose.ANALYTICS && data instanceof Map<?,?> facts
                            && facts.get("metadata") instanceof Map<?,?> metadata && "online-v1".equals(metadata.get("contractVersion")))
                        queriedAt=OffsetDateTime.parse(metadata.get("queriedAt").toString());
                    var result = new AiQueryResult(UUID.randomUUID(), name, query, queriedAt, data);
                    references.put(result.id(),result);
                    results.accept(result);
                    outcome = "success";
                    return json.writeValueAsString(request.purpose()==AiConversations.Purpose.ANALYTICS ? AiAnalyticsTools.forModel(result) : result);
                } catch (BusinessException error) {
                    outcome = "rejected";
                    if(request.purpose()==AiConversations.Purpose.ANALYTICS && error.getReason()!=null && error.getReason().startsWith("ANALYTICS_"))throw error;
                    return json.writeValueAsString(Map.of("code", error.getErrorCode().getCode(), "message",
                            error.getErrorCode().getCode().startsWith("C") ? Messages.text("aiToolExecution.message4") : error.getMessage()));
                } finally {
                    meters.counter("libseat.ai.tools", "tool", name, "outcome", outcome).increment();
                    meters.timer("libseat.ai.tools.duration", "tool", name).record(Duration.ofNanos(System.nanoTime() - started));
                }
            }
        };
    }
}
