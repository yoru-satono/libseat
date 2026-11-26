package com.libseat.ai;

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
            callback("listLibraries", "按名称片段查图书馆，返回真实馆ID和地址。重名或多个匹配须让用户选择，不得随意选馆。page从1开始。", AiQueryTools.LibrariesQuery.class, Set.of(), tools::listLibraries),
            callback("searchAvailableSeats", "查询同一天未来完整时段的真实空位。date为YYYY-MM-DD，startTime/endTime为HH:mm。缺日期或起止时间先追问；floor可为0或负数。area: QUIET安静/DISCUSSION讨论/COMPUTER电脑。未指定馆可查全部馆。每页5个；仅表示无占用，不保证符合个人预约资格和馆规则。", AiQueryTools.SeatQuery.class, Set.of("date", "startTime", "endTime"), tools::searchAvailableSeats),
            callback("getEffectiveRules", "查询馆级有效规则及全局回退来源；未提供libraryId时仅查全局规则。先按真实馆名查ID。", AiQueryTools.RulesQuery.class, Set.of(), tools::getEffectiveRules),
            callback("listMyReservations", "查询当前登录者本人预约；可按status、dateFrom/dateTo筛选，每页10条。动作布尔值由业务服务计算。", AiQueryTools.ReservationsQuery.class, Set.of(), q -> tools.listMyReservations(owner(), q)),
            callback("getMyReservation", "按真实预约编号查询本人预约详情及当前可用动作，不允许查询他人预约。", AiQueryTools.ReservationQuery.class, Set.of("reservationId"), q -> tools.getMyReservation(owner(), q)),
            callback("listMyWaitlists", "查询当前登录者本人候补，按status筛选，每页10条；展示通知时段及到期时间，不能加入或取消候补。", AiQueryTools.WaitlistsQuery.class, Set.of(), q -> tools.listMyWaitlists(owner(), q)));
    }
    List<ToolCallback> analyticsCallbacks(AiAnalyticsTools tools) {
        if(request.purpose()!=AiConversations.Purpose.ANALYTICS || request.userRole()!=com.libseat.entity.UserRole.ADMIN) return List.of();
        return List.of(
            callback("getAnalyticsFilters","按馆名片段查分析库真实图书馆ID及可用楼层区域，多匹配须追问。page从1开始。",AiAnalyticsTools.Filters.class,Set.of(),q -> tools.filters(owner(),q)),
            callback("queryMetrics","查询离线五项运营指标与所选metric每日趋势。日期YYYY-MM-DD，同时不填默认最近7个完整自然日。metric: ROOT_RESERVATIONS/CHECKIN_RATE/NO_SHOW_RATE/USAGE_MINUTES/WAITLIST_CONVERSION_RATE。groupBy TOTAL或LIBRARY，后者按所选指标排名前10。direction ASC或DESC。缺发布日期不排名。",AiAnalyticsTools.Query.class,Set.of(),q -> tools.query(owner(),q)),
            callback("comparePeriods","在同一数据快照比较等长周期并计算差值。dateFrom/dateTo当前期，previousFrom/previousTo前期；前期均不填默认上一等长周期。相同馆/楼层/区域筛选。groupBy LIBRARY同时给各馆排名及其两期变化，勿分两次查询后自己比较。任一期未完整发布禁止差值或排名。metric枚举同queryMetrics。",AiAnalyticsTools.Comparison.class,Set.of(),q -> tools.compare(owner(),q)),
            callback("getPublicationStatus","查日期范围每日发布、缺失日期、质量及数据截点。日期均不填默认最近7个完整自然日；不启动采集或发布。",AiAnalyticsTools.Publication.class,Set.of(),q -> tools.publication(owner(),q)));
    }
    List<ToolCallback> callbacks(AiQueryTools tools,AiActionService actions,Consumer<AiActionView> proposed) {
        this.proposed=proposed;
        var callbacks=new ArrayList<>(callbacks(tools));
        if(actions!=null && request.conversationId()!=null) {
            callbacks.add(callback("prepareReservation","从真实searchAvailableSeats结果准备预约确认卡。sourceResultId取工具结果id，targetId取选中的座位id。只准备，不代表预约成功；必须由用户点击确认。每轮只准备一项。",PrepareQuery.class,Set.of("sourceResultId","targetId"),q -> prepare(actions,"CREATE",q)));
            callbacks.add(callback("prepareCancellation","从本人预约查询结果准备取消确认卡。sourceResultId取查询结果id，targetId取预约id。仅准备，不执行取消，必须由用户点击确认。",PrepareQuery.class,Set.of("sourceResultId","targetId"),q -> prepare(actions,"CANCEL",q)));
        }
        return callbacks;
    }
    private AiActionView prepare(AiActionService actions,String type,PrepareQuery query) {
        var source=references.get(query.sourceResultId());
        if(source==null) throw new BusinessException(ErrorCode.PARAM_INVALID,"请先查询目标，不能编造查询结果编号");
        var selection=AiActionSelection.resolve(type,source,query.targetId());
        if(prepared!=null) {
            if(prepared.equals(selection)) return actions.get(owner(),preparedView.id());
            throw new BusinessException(ErrorCode.PARAM_INVALID,"本轮已准备一项操作，修改需求请发送新消息");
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
                    if(data instanceof AiActionView view) {
                        proposed.accept(view); outcome="success"; return json.writeValueAsString(view);
                    }
                    var result = new AiQueryResult(UUID.randomUUID(), name, query, OffsetDateTime.now(clock), data);
                    references.put(result.id(),result);
                    results.accept(result);
                    outcome = "success";
                    return json.writeValueAsString(request.purpose()==AiConversations.Purpose.ANALYTICS ? AiAnalyticsTools.forModel(result) : result);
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
