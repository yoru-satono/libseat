using System.Text.Json;
using System.Text.Json.Nodes;

namespace LibSeat.Api;

internal sealed record AiAnalyticsStatus(string Kind, string Mode, bool Enabled, bool Available, string? Reason);
internal sealed record AiAnalyticsMetrics(string Kind, AnalyticsMetadata Metadata, AnalyticsFilter Filter, string Metric, string GroupBy,
    string Direction, AnalyticsPeriod Current, AnalyticsPeriod? Previous, bool Comparable, string? ComparisonReason,
    AnalyticsChange? Change, IReadOnlyDictionary<string, AnalyticsChange?> Changes, IReadOnlyList<AnalyticsRankingItem> Ranking,
    int ExcludedLibraries, int TotalLibraries, DateTimeOffset QueriedAt);

internal sealed class AiAnalyticsToolError(string reason) : Exception(reason)
{
    internal string Reason { get; } = reason;
}

internal sealed class AiAnalyticsTools(AnalyticsService service, AnalyticsConnection connection, TimeProvider clock)
{
    private sealed record Filters(string? Name, int? Page);
    private sealed record Status;
    private sealed class Rejected(string code, string message) : Exception(message)
    {
        internal string Code { get; } = code;
    }
    private record Scope(DateOnly? DateFrom, DateOnly? DateTo, Guid? LibraryId, short? Floor, string? Area);
    private sealed record Trend(DateOnly? DateFrom, DateOnly? DateTo, Guid? LibraryId, short? Floor, string? Area, string? Metric)
        : Scope(DateFrom, DateTo, LibraryId, Floor, Area);
    private record Metrics(DateOnly? DateFrom, DateOnly? DateTo, Guid? LibraryId, short? Floor, string? Area,
        string? Metric, string? GroupBy, string? Direction) : Scope(DateFrom, DateTo, LibraryId, Floor, Area);
    private sealed record Comparison(DateOnly? DateFrom, DateOnly? DateTo, Guid? LibraryId, short? Floor, string? Area,
        string? Metric, string? GroupBy, string? Direction, DateOnly? PreviousFrom, DateOnly? PreviousTo)
        : Metrics(DateFrom, DateTo, LibraryId, Floor, Area, Metric, GroupBy, Direction);

    private static readonly (string, string[]) Area = ("area", ["QUIET", "DISCUSSION", "COMPUTER"]);
    private static readonly (string, string[]) Metric = ("metric", Enum.GetNames<AnalyticsMetric>());
    private static readonly (string, string[]) Group = ("groupBy", ["TOTAL", "LIBRARY"]);
    private static readonly (string, string[]) Direction = ("direction", ["ASC", "DESC"]);

    internal static AiToolDefinition[] Describe(bool english) =>
    [
        AiQueryTools.Describe<Filters>("getAnalyticsFilters", english),
        AiQueryTools.Describe<Metrics>("queryMetrics", english, null, Area, Metric, Group, Direction),
        AiQueryTools.Describe<Comparison>("comparePeriods", english, null, Area, Metric, Group, Direction),
        AiQueryTools.Describe<Status>("getAnalyticsStatus", english),
        AiQueryTools.Describe<Scope>("getWaitlistProcess", english, null, Area),
        AiQueryTools.Describe<Trend>("queryTrends", english, null, Area, Metric)
    ];

    internal async Task<(AiToolReply Reply, AiQueryResult? Result)> ExecuteAsync(AiToolCall call, Guid admin, bool english, CancellationToken ct)
    {
        try
        {
            var query = call.Name switch
            {
                "getAnalyticsFilters" => (object)Read<Filters>(),
                "queryMetrics" => Read<Metrics>(),
                "comparePeriods" => Read<Comparison>(),
                "getAnalyticsStatus" => Read<Status>(),
                "getWaitlistProcess" => Read<Scope>(),
                "queryTrends" => Read<Trend>(),
                _ => throw new JsonException()
            };
            var data = query switch
            {
                Filters filters => await FiltersAsync(admin, filters, english, ct),
                Metrics metrics => await CompareAsync(admin, metrics, english, ct),
                Status => await StatusAsync(admin, english, ct),
                Trend trend => Data(await service.TrendsAsync(admin, Period(trend, english), SelectMetric(trend.Metric), english, ct)),
                Scope scope => Data(await service.WaitlistProcessAsync(admin, Period(scope, english), english, ct)),
                _ => throw new InvalidOperationException("Unknown analytics query type.")
            };
            var queriedAt = data switch
            {
                AiAnalyticsMetrics metrics => metrics.Metadata.QueriedAt,
                AnalyticsTrend trend => trend.Metadata.QueriedAt,
                AnalyticsWaitlistProcess process => process.Metadata.QueriedAt,
                _ => clock.GetUtcNow()
            };
            var result = new AiQueryResult(Guid.NewGuid(), call.Name, query, queriedAt, data);
            return (new(call, ForModel(result)!.ToJsonString()), result);
        }
        catch (JsonException)
        {
            return Reject("A0400", AiText.Message(english, "aiToolExecution.message3"));
        }
        catch (AiFailure failure)
        {
            return Reject(failure.Code, failure.Result<object>(english).Message);
        }
        catch (Rejected error)
        {
            return Reject(error.Code, error.Message);
        }

        T Read<T>() where T : class => JsonSerializer.Deserialize<T>(call.Arguments, AiQueryTools.Input) ?? throw new JsonException();
        (AiToolReply, AiQueryResult?) Reject(string code, string message) =>
            (new(call, JsonSerializer.Serialize(new { code, message }, AiText.Wire)), null);
    }

    private async Task<object> FiltersAsync(Guid owner, Filters query, bool english, CancellationToken ct)
    {
        var page = query.Page ?? 1;
        if (page is < 1 or > 1000) throw new AiFailure("A0400", "aiQueryTools.message7");
        var rows = Data(await service.FiltersAsync(owner, english, ct));
        var name = query.Name?.Trim() ?? "";
        var matches = rows.Libraries.Where(row => row.Name.Contains(name, StringComparison.OrdinalIgnoreCase)).ToArray();
        var items = matches.Skip((page - 1) * 20).Take(20).ToArray();
        var ids = items.Select(item => item.Id).ToHashSet();
        return new { items, total = matches.Length, page, pageSize = 20, locations = rows.Locations.Where(row => ids.Contains(row.LibraryId)) };
    }

    private async Task<AiAnalyticsMetrics> CompareAsync(Guid owner, Metrics query, bool english, CancellationToken ct)
    {
        if (query.GroupBy is not (null or "TOTAL" or "LIBRARY") || query.Direction is not (null or "ASC" or "DESC"))
            throw new JsonException();
        var metric = SelectMetric(query.Metric);
        var previous = query as Comparison;
        var group = query.GroupBy ?? "TOTAL";
        var direction = query.Direction ?? "DESC";
        var data = Data(await service.CompareAsync(owner, Period(query, english),
            new(previous?.PreviousFrom, previous?.PreviousTo, metric, group == "LIBRARY", direction == "DESC",
                previous is not null, ExcludeSmallSamples: false), english, ct));
        return new(data.Previous is null ? "METRICS" : "COMPARISON", data.Metadata, data.Filter, metric.ToString(), group, direction,
            data.Current, data.Previous, data.Comparable, data.ComparisonReason, data.Changes.GetValueOrDefault(metric.ToString()),
            data.Changes, data.Ranking, data.ExcludedLibraries, data.TotalLibraries, data.Metadata.QueriedAt);
    }

    private async Task<AiAnalyticsStatus> StatusAsync(Guid owner, bool english, CancellationToken ct)
    {
        if (!connection.Enabled) return new("STATUS", "online", false, false, "ANALYTICS_DISABLED");
        var result = await service.ProbeAsync(owner, english, ct);
        if (result.Code == "00000") return new("STATUS", "online", true, true, null);
        if (result.Code.StartsWith('C')) return new("STATUS", "online", true, false, result.Reason ?? "ANALYTICS_UNAVAILABLE");
        throw new Rejected(result.Code, result.Message);
    }

    private AnalyticsQuery Period(Scope scope, bool english)
    {
        if (scope.Area is not (null or "QUIET" or "DISCUSSION" or "COMPUTER")) throw new JsonException();
        if (scope.DateFrom.HasValue != scope.DateTo.HasValue)
            throw new AiFailure("A0400", "aiAnalyticsTools.message6");
        var today = DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(clock.GetUtcNow(), AnalyticsService.BusinessZone).DateTime);
        return new(scope.DateFrom ?? today.AddDays(-7), scope.DateTo ?? today.AddDays(-1), scope.LibraryId, scope.Floor, scope.Area);
    }

    private static AnalyticsMetric SelectMetric(string? value) => value is null ? AnalyticsMetric.ROOT_RESERVATIONS
        : Enum.TryParse<AnalyticsMetric>(value, out var metric) && metric.ToString() == value ? metric : throw new JsonException();

    private static T Data<T>(ApiResult<T> result) where T : class
    {
        if (result.Data is { } data) return data;
        if (result.Reason is { } reason && reason.StartsWith("ANALYTICS_", StringComparison.Ordinal))
            throw new AiAnalyticsToolError(reason);
        throw new Rejected(result.Code, result.Message);
    }

    internal static JsonNode? ForModel(object value)
    {
        var json = JsonSerializer.SerializeToNode(value, AiText.Wire);
        Compact(json);
        return json;
    }

    private static void Compact(JsonNode? node)
    {
        if (node is JsonObject value)
        {
            foreach (var key in new[] { "daily", "buckets", "partitions", "publishedDates" }) value.Remove(key);
            if ((string?)value["kind"] == "TREND") value.Remove("period");
            foreach (var key in new[] { "dates", "spans", "samples" })
            {
                if (value[key] is not JsonArray array || array.Count <= 10) continue;
                value[key + "Total"] = array.Count;
                value[key + "Truncated"] = true;
                value[key] = new JsonArray(array.Take(10).Select(item => item?.DeepClone()).ToArray());
            }
            if (value["missingDates"] is JsonArray missing && missing.Count > 31)
            {
                value["missingDateCount"] = missing.Count;
                value["missingDates"] = new JsonArray(missing.Take(31).Select(item => item?.DeepClone()).ToArray());
            }
            foreach (var entry in value.ToArray()) Compact(entry.Value);
        }
        else if (node is JsonArray array)
            foreach (var item in array) Compact(item);
    }
}
