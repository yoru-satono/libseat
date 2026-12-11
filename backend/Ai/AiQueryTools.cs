using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.Json.Serialization.Metadata;
using Npgsql;

namespace LibSeat.Api;

internal sealed class AiQueryTools(LibraryCatalog libraries, ReservationService reservations, NpgsqlDataSource database, TimeProvider clock)
{
    internal static readonly JsonSerializerOptions Input = new(AiText.Wire)
    {
        PropertyNameCaseInsensitive = false,
        NumberHandling = JsonNumberHandling.Strict,
        UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow,
        TypeInfoResolver = new DefaultJsonTypeInfoResolver()
    };

    private sealed record LibrariesQuery(string? Name, int? Page);
    private sealed record SeatQuery(Guid? LibraryId, DateOnly? Date, string? StartTime, string? EndTime,
        short? Floor, string? Area, bool? HasPower, bool? HasComputer, bool? HasWindow, int? Page);
    private sealed record RulesQuery(Guid? LibraryId);
    private sealed record ReservationsQuery(string? Status, DateOnly? DateFrom, DateOnly? DateTo, int? Page);
    private sealed record ReservationQuery(Guid? ReservationId);
    private sealed record WaitlistsQuery(string? Status, int? Page);

    private static readonly string[] ReservationStatuses = ["ACTIVE", "CHECKED_IN", "IN_USE", "COMPLETED", "CANCELLED", "NO_SHOW"];
    private static readonly string[] WaitlistStatuses = ["WAITING", "NOTIFIED", "EXPIRED", "CONVERTED"];
    private static readonly string[] Areas = ["QUIET", "DISCUSSION", "COMPUTER"];

    private sealed record Definition(string Name, Type InputType, JsonElement Schema);
    private sealed record QueryAnswer(object Query, object Data);
    private sealed class QueryRejected(string code, string message) : Exception(message)
    {
        internal string Code { get; } = code;
    }

    private static readonly Definition[] Definitions =
    [
        Define<LibrariesQuery>("listLibraries"),
        Define<SeatQuery>("searchAvailableSeats", ["date", "startTime", "endTime"], ("area", Areas)),
        Define<RulesQuery>("getEffectiveRules"),
        Define<ReservationsQuery>("listMyReservations", [], ("status", ReservationStatuses)),
        Define<ReservationQuery>("getMyReservation", ["reservationId"]),
        Define<WaitlistsQuery>("listMyWaitlists", [], ("status", WaitlistStatuses))
    ];

    internal static IReadOnlyList<AiToolDefinition> Describe(bool english) => Definitions
        .Select(tool => new AiToolDefinition(tool.Name, tool.Schema, AiText.Description(english, tool.Name))).ToArray();

    internal static AiToolDefinition Describe<T>(string name, bool english, string[]? required = null,
        params (string Field, string[] Values)[] choices) =>
        new(name, Define<T>(name, required, choices).Schema, AiText.Description(english, name));

    internal async Task<(AiToolReply Reply, AiQueryResult? Result)> ExecuteAsync(AiToolCall call, Guid owner, bool english,
        CancellationToken ct)
    {
        var tool = Definitions.FirstOrDefault(item => item.Name == call.Name);
        if (tool is null) return Reject(call, "A0400", AiText.Message(english, "aiToolExecution.message3"));
        try
        {
            var query = JsonSerializer.Deserialize(call.Arguments, tool.InputType, Input) ?? throw new JsonException();
            var answer = query switch
            {
                LibrariesQuery value => new QueryAnswer(value, await LibrariesAsync(value, english, ct)),
                SeatQuery value => await SeatsAsync(value, english, ct),
                RulesQuery value => new QueryAnswer(value, await RulesAsync(value, english, ct)),
                ReservationsQuery value => new QueryAnswer(value, await ReservationsAsync(owner, value, english, ct)),
                ReservationQuery value => new QueryAnswer(value, await ReservationAsync(owner, value, english, ct)),
                WaitlistsQuery value => new QueryAnswer(value, await WaitlistsAsync(owner, value, english, ct)),
                _ => throw new InvalidOperationException("Unexpected AI tool query type.")
            };
            ct.ThrowIfCancellationRequested();
            var result = new AiQueryResult(Guid.NewGuid(), tool.Name, answer.Query,
                TimeZoneInfo.ConvertTime(clock.GetUtcNow(), AiText.Zone), answer.Data);
            return (new(call, JsonSerializer.Serialize(result, AiText.Wire)), result);
        }
        catch (JsonException)
        {
            return Reject(call, "A0400", AiText.Message(english, "aiToolExecution.message3"));
        }
        catch (QueryRejected error)
        {
            return Reject(call, error.Code, error.Code.StartsWith('C') ? AiText.Message(english, "aiToolExecution.message4") : error.Message);
        }
    }

    private async Task<object> LibrariesAsync(LibrariesQuery query, bool english, CancellationToken ct)
    {
        var page = Page(query.Page, english);
        var name = query.Name?.Trim() ?? "";
        var matches = Data(await libraries.ListAsync(ct)).Where(library => library.Name.Contains(name, StringComparison.OrdinalIgnoreCase))
            .OrderBy(library => library.Name, StringComparer.Ordinal).ToArray();
        var items = matches.Skip((page - 1) * 20).Take(20).Select(library => new { library.Id, library.Name, library.Address }).ToArray();
        return new PageResult<object>(items, matches.Length, page, 20, (matches.Length + 19) / 20);
    }

    private async Task<QueryAnswer> SeatsAsync(SeatQuery query, bool english, CancellationToken ct)
    {
        ValidateChoice(query.Area, Areas);
        if (query.Date is not { } date || query.StartTime is null || query.EndTime is null)
            throw Invalid(english, "aiQueryTools.message");
        if (!ApiLocalTime.TryParse(query.StartTime, out var start) || !ApiLocalTime.TryParse(query.EndTime, out var end))
            throw new JsonException();
        if (start >= end) throw Invalid(english, "aiQueryTools.message2");
        if (start.Ticks % TimeSpan.TicksPerMinute != 0 || end.Ticks % TimeSpan.TicksPerMinute != 0)
            throw Invalid(english, "aiQueryTools.message3");
        if (date.ToDateTime(start) < TimeZoneInfo.ConvertTime(clock.GetUtcNow(), AiText.Zone).DateTime)
            throw Invalid(english, "aiQueryTools.message4");

        if (query.LibraryId is { } id) Data(await libraries.GetAsync(id, english, ct));
        var rows = Data(await SeatCatalog.ListSeatsAsync(database, query.LibraryId, "AVAILABLE", Page(query.Page, english), 5, ct,
            query.Floor, query.Area, query.HasComputer, query.HasPower, query.HasWindow, true, date, start, end));
        var items = rows.Items.Select(seat => new
        {
            seat.Id, seat.LibraryId, seat.LibraryName, seat.SeatNo, seat.Floor, seat.Area,
            seat.HasPower, seat.HasComputer, seat.HasWindow, seat.AvailableForPeriod
        }).ToArray();
        return new(query with { StartTime = TimeText(start), EndTime = TimeText(end) },
            new PageResult<object>(items, rows.Total, rows.Page, rows.PageSize, rows.TotalPages));
    }

    private async Task<object> RulesAsync(RulesQuery query, bool english, CancellationToken ct)
    {
        var requestedName = query.LibraryId is { } id ? Data(await libraries.GetAsync(id, english, ct)).Name : null;
        var rules = Data(await SystemRulesCatalog.ReadRulesAsync(database, query.LibraryId, english, ct));
        return new
        {
            requestedLibraryId = query.LibraryId, requestedLibraryName = requestedName,
            source = rules.LibraryId is null ? "GLOBAL" : "LIBRARY", rules,
            cancelBeforeMinutes = ReservationService.CancelBeforeMinutes,
            renewBeforeMinutes = ReservationService.RenewBeforeMinutes
        };
    }

    private async Task<object> ReservationsAsync(Guid owner, ReservationsQuery query, bool english, CancellationToken ct)
    {
        ValidateChoice(query.Status, ReservationStatuses);
        if (query.DateFrom > query.DateTo) throw Invalid(english, "aiQueryTools.message5");
        return Data(await reservations.ListAsync(owner, query.Status, query.DateFrom, query.DateTo, Page(query.Page, english), 10, english, ct));
    }

    private async Task<object> ReservationAsync(Guid owner, ReservationQuery query, bool english, CancellationToken ct)
    {
        if (query.ReservationId is not { } id) throw Invalid(english, "aiQueryTools.message6");
        return Data(await reservations.GetAsync(owner, id, english, ct));
    }

    private async Task<object> WaitlistsAsync(Guid owner, WaitlistsQuery query, bool english, CancellationToken ct)
    {
        ValidateChoice(query.Status, WaitlistStatuses);
        return Data(await reservations.ListWaitlistsAsync(owner, query.Status, Page(query.Page, english), 10, ct));
    }

    private static string TimeText(TimeOnly time) => time.ToString("HH:mm:ss", System.Globalization.CultureInfo.InvariantCulture);

    private static void ValidateChoice(string? value, string[] choices)
    {
        if (value is not null && !choices.Contains(value, StringComparer.Ordinal)) throw new JsonException();
    }

    private static int Page(int? number, bool english) => number is < 1 or > 1000
        ? throw Invalid(english, "aiQueryTools.message7") : number ?? 1;

    private static T Data<T>(ApiResult<T> result) where T : class =>
        result.Data ?? throw new QueryRejected(result.Code, result.Message);

    private static QueryRejected Invalid(bool english, string key) => new("A0400", AiText.Message(english, key));

    private static (AiToolReply, AiQueryResult?) Reject(AiToolCall call, string code, string message) =>
        (new(call, JsonSerializer.Serialize(new { code, message }, AiText.Wire)), null);

    private static Definition Define<T>(string name, string[]? required = null, params (string Field, string[] Values)[] choices)
    {
        var properties = new Dictionary<string, object>();
        foreach (var field in Input.GetTypeInfo(typeof(T)).Properties)
        {
            var type = Nullable.GetUnderlyingType(field.PropertyType) ?? field.PropertyType;
            var property = new Dictionary<string, object> { ["type"] = type == typeof(bool) ? "boolean" :
                type == typeof(int) || type == typeof(short) ? "integer" : "string" };
            if (type == typeof(Guid)) property["format"] = "uuid";
            if (type == typeof(DateOnly)) property["format"] = "date";
            if (field.Name is "startTime" or "endTime") property["description"] = "HH:mm (24-hour time)";
            foreach (var (key, values) in choices)
                if (field.Name == key) property["enum"] = values;
            properties.Add(field.Name, property);
        }
        var schema = JsonSerializer.SerializeToElement(new { type = "object", properties, required = required ?? [], additionalProperties = false });
        return new(name, typeof(T), schema);
    }
}
