package com.libseat.ai;

import com.libseat.common.ErrorCode;
import com.libseat.exception.BusinessException;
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

    AiToolExecution(AiGateway.Request request, BooleanSupplier subscribed, Consumer<AiQueryResult> results,
            Clock clock, MeterRegistry meters) {
        this.request = request; this.subscribed = subscribed; this.results = results;
        this.clock = clock; this.meters = meters;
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
            callback("listLibraries", "按名称片段查图书馆，返回真实馆ID和地址。重名或多个匹配须让用户选择，不得随意选馆。page从1开始。", AiQueryTools.LibrariesQuery.class, Set.of(), tools::listLibraries),
            callback("searchAvailableSeats", "查询同一天未来完整时段的真实空位。date为YYYY-MM-DD，startTime/endTime为HH:mm。缺日期或起止时间先追问；floor可为0或负数。area: QUIET安静/DISCUSSION讨论/COMPUTER电脑。未指定馆可查全部馆。每页5个；仅表示无占用，不保证符合个人预约资格和馆规则。", AiQueryTools.SeatQuery.class, Set.of("date", "startTime", "endTime"), tools::searchAvailableSeats),
            callback("getEffectiveRules", "查询馆级有效规则及全局回退来源；未提供libraryId时仅查全局规则。先按真实馆名查ID。", AiQueryTools.RulesQuery.class, Set.of(), tools::getEffectiveRules),
            callback("listMyReservations", "查询当前登录者本人预约；可按status、dateFrom/dateTo筛选，每页10条。动作布尔值由业务服务计算。", AiQueryTools.ReservationsQuery.class, Set.of(), q -> tools.listMyReservations(owner(), q)),
            callback("getMyReservation", "按真实预约编号查询本人预约详情及当前可用动作，不允许查询他人预约。", AiQueryTools.ReservationQuery.class, Set.of("reservationId"), q -> tools.getMyReservation(owner(), q)),
            callback("listMyWaitlists", "查询当前登录者本人候补，按status筛选，每页10条；展示通知时段及到期时间，不能加入或取消候补。", AiQueryTools.WaitlistsQuery.class, Set.of(), q -> tools.listMyWaitlists(owner(), q)));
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
                        return json.writeValueAsString(Map.of("code", "A0400", "message", "参数无效或包含不支持字段，请按工具定义修正；缺少日期或时间时向用户追问"));
                    }
                    Object data = action.apply(query);
                    checkActive();
                    var result = new AiQueryResult(UUID.randomUUID(), name, query, OffsetDateTime.now(clock), data);
                    results.accept(result);
                    outcome = "success";
                    return json.writeValueAsString(result);
                } catch (BusinessException error) {
                    outcome = "rejected";
                    return json.writeValueAsString(Map.of("code", error.getErrorCode().getCode(), "message",
                            error.getErrorCode().getCode().startsWith("C") ? "业务查询暂时不可用，请稍后重试" : error.getMessage()));
                } finally {
                    meters.counter("libseat.ai.tools", "tool", name, "outcome", outcome).increment();
                    meters.timer("libseat.ai.tools.duration", "tool", name).record(Duration.ofNanos(System.nanoTime() - started));
                }
            }
        };
    }
}
