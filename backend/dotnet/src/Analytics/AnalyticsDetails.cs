using System.Text.Json;
using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed record AnalyticsRecords(AnalyticsMetadata Metadata, AnalyticsFilter Filter, DateOnly DateFrom, DateOnly DateTo,
    long Total, int Page, int PageSize, IReadOnlyList<JsonElement> Items);
public sealed record AnalyticsEvents(AnalyticsMetadata Metadata, Guid WaitlistId, bool Complete, long Total,
    int Page, int PageSize, IReadOnlyList<JsonElement> Items);
public sealed record AnalyticsProcessCoverage(DateTimeOffset? CollectionStartedAt, long CompleteCount,
    long IncompleteCount, string Status, IReadOnlyList<string> ReasonCodes);
public sealed record AnalyticsReasonCount(string Reason, long Count);
public sealed record AnalyticsConversionSources(long WaitlistConfirm, long ReservationMatch);
public sealed record AnalyticsNotifiedConversion(long Numerator, long Denominator, decimal? Rate, AnalyticsConversionSources Sources);
public sealed record AnalyticsWaitingDuration(decimal? AverageMinutes, long SampleCount);
public sealed record AnalyticsWaitlistProcess(string Kind, AnalyticsMetadata Metadata, AnalyticsFilter Filter, DateOnly DateFrom,
    DateOnly DateTo, string PeriodStatus, AnalyticsProcessCoverage Coverage, IReadOnlyList<AnalyticsReasonCount> TerminalReasons,
    AnalyticsNotifiedConversion NotifiedConversion, long PendingNotifiedCount,
    AnalyticsWaitingDuration CreationToTermination, AnalyticsWaitingDuration CreationToConversion);

internal enum AnalyticsReservationCohort { ALL, CHECKED, NO_SHOW, CANCELLED, ACTIVE, DETERMINED }
internal enum AnalyticsWaitlistCohort { ALL, COMPLETE, INCOMPLETE, TERMINATED, NOTIFIED_TERMINATED, NOTIFIED_CONVERTED,
    PENDING_NOTIFIED, CONVERTED, EXPIRED, PENDING }

public sealed partial class AnalyticsService
{
    private static readonly string ProcessSql = LoadSql("waitlist-process");
    // Both the aggregate and the detail list use the same cutoff and definitions of process evidence.
    private static readonly string ProcessCte = ProcessSql[..ProcessSql.IndexOf("\nselect jsonb_build_object(", StringComparison.Ordinal)] + "\n";
    private static readonly string[] TerminalReasons = ["CANCELLED", "WAIT_EXPIRED", "OFFER_EXPIRED", "INELIGIBLE", "CONVERTED"];
    private const string RecordFields = """
        r.seat_id AS "seatId", s.seat_no AS "seatNo", s.library_id AS "libraryId", l.name AS "libraryName",
        s.floor, s.area::text AS area, r.date, r.start_time::text AS "startTime", r.end_time::text AS "endTime", r.status::text AS status
        """;
    private const string CheckedRoot = "r.status IN ('CHECKED_IN', 'IN_USE', 'COMPLETED') AND r.checkin_at IS NOT NULL";
    private const string RecordOrder = "date DESC, id";
    private const string EventOrder = "\"occurredAt\", id";

    internal Task<ApiResult<AnalyticsWaitlistProcess>> WaitlistProcessAsync(Guid adminId, AnalyticsQuery query,
        bool english, CancellationToken ct) =>
        ReadAsync(adminId, "waitlistProcess", english, async (transaction, token) =>
        {
            var scope = await ReadScopeAsync(transaction, query, token, missingLibraryReason: null);
            return await ReadWaitlistProcessAsync(transaction, query, scope, Metadata(scope.AsOf), token);
        }, ct);

    private static async Task<AnalyticsWaitlistProcess> ReadWaitlistProcessAsync(NpgsqlTransaction transaction,
        AnalyticsQuery query, AnalyticsScope scope, AnalyticsMetadata metadata, CancellationToken token)
    {
        await using var command = new NpgsqlCommand(ProcessSql, transaction.Connection, transaction);
        BindScope(command, query);
        command.Bind("asOf", NpgsqlDbType.TimestampTz, scope.AsOf);
        using var document = JsonDocument.Parse((string)(await command.ExecuteScalarAsync(token))!);
        var facts = document.RootElement;
        var started = facts.GetProperty("startedAt");
        var startedAt = started.ValueKind == JsonValueKind.Null ? (DateTimeOffset?)null : started.GetDateTimeOffset().ToUniversalTime();
        var complete = Count("complete");
        var incomplete = Count("incomplete");
        var reasons = new List<string>();
        var startOfDay = TimeZoneInfo.ConvertTimeToUtc(query.From.ToDateTime(TimeOnly.MinValue), BusinessTime.Zone);
        if (startedAt is null || startOfDay < startedAt.Value) reasons.Add("BEFORE_COLLECTION");
        if (incomplete != 0) reasons.Add("INCOMPLETE_PROCESS");
        if (complete == 0) reasons.Add("NO_COMPLETE_SAMPLES");
        var coverage = new AnalyticsProcessCoverage(startedAt, complete, incomplete,
            reasons.Count == 0 ? "SUFFICIENT" : "INSUFFICIENT", reasons);
        var distribution = facts.GetProperty("reasons");
        AnalyticsReasonCount[] terminalReasons = complete == 0 ? [] : TerminalReasons.Select(reason =>
            new AnalyticsReasonCount(reason, distribution.TryGetProperty(reason, out _) ? AnalyticsProjection.Number(distribution, reason) : 0)).ToArray();
        var numerator = Count("convertedNotified");
        var denominator = Count("terminalNotified");
        return new AnalyticsWaitlistProcess("WAITLIST_PROCESS", metadata, scope.Filter, query.From, query.To,
            AnalyticsProjection.Status(query.To, scope.Today), coverage, terminalReasons,
            new(numerator, denominator, AnalyticsProjection.Divide(numerator, denominator), new(Count("confirm"), Count("match"))),
            Count("pendingNotified"), Duration("terminationMinutes", "terminalSamples"), Duration("conversionMinutes", "conversionSamples"));

        long Count(string name) => AnalyticsProjection.Number(facts, name);
        AnalyticsWaitingDuration Duration(string minutes, string samples)
        {
            var value = facts.GetProperty(minutes);
            return new(value.ValueKind == JsonValueKind.Null ? null : Math.Round(value.GetDecimal(), 8, MidpointRounding.AwayFromZero),
                Count(samples));
        }
    }

    internal Task<ApiResult<AnalyticsRecords>> ReservationRecordsAsync(Guid adminId, AnalyticsQuery query,
        AnalyticsReservationCohort cohort, int page, int pageSize, bool english, CancellationToken ct) =>
        ReadAsync(adminId, "reservationRecords", english, async (transaction, token) =>
        {
            var scope = await ReadScopeAsync(transaction, query, token, missingLibraryReason: null);
            ValidatePage(page, pageSize);
            var condition = cohort switch
            {
                AnalyticsReservationCohort.ALL => "TRUE",
                AnalyticsReservationCohort.CHECKED => CheckedRoot,
                AnalyticsReservationCohort.DETERMINED => $"({CheckedRoot}) OR r.status = 'NO_SHOW'",
                _ => "r.status = CAST(@cohort AS reservation_status)"
            };
            var matching = $"""
                SELECT r.reservation_id AS id, {RecordFields},
                    r.checkin_at AS "checkinAt", r.completed_at AS "completedAt"
                FROM reservations r JOIN seats s USING (seat_id) JOIN libraries l USING (library_id)
                WHERE r.parent_id IS NULL AND r.date BETWEEN @from AND @to
                    AND (@library IS NULL OR s.library_id = @library) AND (@floor IS NULL OR s.floor = @floor)
                    AND (@area IS NULL OR s.area::text = @area) AND ({condition})
                """;
            await using var command = PageCommand(transaction, "", matching, RecordOrder);
            BindScope(command, query);
            if (cohort is not (AnalyticsReservationCohort.ALL or AnalyticsReservationCohort.CHECKED or AnalyticsReservationCohort.DETERMINED))
                command.Bind("cohort", NpgsqlDbType.Text, cohort.ToString());
            var rows = await ReadPageAsync(command, page, pageSize, token);
            return new AnalyticsRecords(Metadata(scope.AsOf), scope.Filter, query.From, query.To, rows.Total, page, pageSize, rows.Items);
        }, ct);

    internal Task<ApiResult<AnalyticsRecords>> WaitlistRecordsAsync(Guid adminId, AnalyticsQuery query, AnalyticsWaitlistCohort cohort,
        string? state, string? reason, string? source, int page, int pageSize, bool english, CancellationToken ct) =>
        ReadAsync(adminId, "waitlistRecords", english, async (transaction, token) =>
        {
            var scope = await ReadScopeAsync(transaction, query, token, missingLibraryReason: null);
            ValidatePage(page, pageSize);
            if (state is not (null or "WAITING" or "NOTIFIED" or "EXPIRED" or "CONVERTED") ||
                (reason is not null && !TerminalReasons.Contains(reason)) ||
                source is not (null or "WAITLIST_CONFIRM" or "RESERVATION_MATCH"))
                throw new AnalyticsFailure("A0400", null);

            var condition = cohort switch
            {
                AnalyticsWaitlistCohort.ALL => "TRUE",
                AnalyticsWaitlistCohort.COMPLETE => "p.created IS NOT NULL",
                AnalyticsWaitlistCohort.INCOMPLETE => "p.created IS NULL",
                AnalyticsWaitlistCohort.TERMINATED => "p.created IS NOT NULL AND p.terminal IS NOT NULL",
                AnalyticsWaitlistCohort.NOTIFIED_TERMINATED => "p.created IS NOT NULL AND p.notified AND p.terminal IS NOT NULL",
                AnalyticsWaitlistCohort.NOTIFIED_CONVERTED => "p.created IS NOT NULL AND p.notified AND p.reason = 'CONVERTED'",
                AnalyticsWaitlistCohort.PENDING_NOTIFIED => "p.created IS NOT NULL AND p.notified AND p.terminal IS NULL",
                AnalyticsWaitlistCohort.PENDING => "r.status IN ('WAITING', 'NOTIFIED')",
                _ => "r.status = CAST(@cohort AS waitlist_status)"
            };
            var matching = $"""
                SELECT r.waitlist_id AS id, {RecordFields}, (p.created IS NOT NULL) AS complete, p.notified, p.reason, p.source,
                    p.created AS "createdAt", p.terminal AS "terminalAt", r.notified_at AS "notifiedAt", r.expires_at AS "expiresAt",
                    r.offered_start_time::text AS "offeredStartTime", r.offered_end_time::text AS "offeredEndTime"
                FROM processes p JOIN waitlists r USING (waitlist_id) JOIN seats s USING (seat_id) JOIN libraries l USING (library_id)
                WHERE ({condition}) AND (@state IS NULL OR r.status::text = @state)
                    AND (@reason IS NULL OR (p.created IS NOT NULL AND p.reason = @reason))
                    AND (@source IS NULL OR (p.created IS NOT NULL AND p.source = @source))
                """;
            await using var command = PageCommand(transaction, ProcessCte, matching, RecordOrder);
            BindScope(command, query);
            command.Bind("asOf", NpgsqlDbType.TimestampTz, scope.AsOf);
            command.Bind("state", NpgsqlDbType.Text, state);
            command.Bind("reason", NpgsqlDbType.Text, reason);
            command.Bind("source", NpgsqlDbType.Text, source);
            if (cohort is AnalyticsWaitlistCohort.CONVERTED or AnalyticsWaitlistCohort.EXPIRED)
                command.Bind("cohort", NpgsqlDbType.Text, cohort.ToString());
            var rows = await ReadPageAsync(command, page, pageSize, token);
            return new AnalyticsRecords(Metadata(scope.AsOf), scope.Filter, query.From, query.To, rows.Total, page, pageSize, rows.Items);
        }, ct);

    internal Task<ApiResult<AnalyticsEvents>> WaitlistEventsAsync(Guid adminId, Guid id, int page,
        int pageSize, bool english, CancellationToken ct) =>
        ReadAsync(adminId, "waitlistEvents", english, async (transaction, token) =>
        {
            ValidatePage(page, pageSize);
            await using var lookup = new NpgsqlCommand("SELECT EXISTS (SELECT FROM waitlists WHERE waitlist_id = @id)",
                transaction.Connection, transaction);
            lookup.Bind("id", NpgsqlDbType.Uuid, id);
            if (await lookup.ExecuteScalarAsync(token) is not true) throw new AnalyticsFailure("A0410", null);
            var asOf = Cutoff();

            const string matching = """
                SELECT event_id AS id, occurred_at AS "occurredAt", from_status AS "fromStatus", to_status AS "toStatus",
                    event_type AS type, terminal_reason AS reason, conversion_source AS source, reservation_id AS "reservationId",
                    offered_start_time::text AS "offeredStartTime", offered_end_time::text AS "offeredEndTime",
                    notification_deadline AS "notificationDeadline"
                FROM waitlist_events WHERE waitlist_id = @id AND occurred_at <= @asOf
                """;
            await using var command = PageCommand(transaction, "", matching, EventOrder);
            BindEvents(command, id, asOf);
            var rows = await ReadPageAsync(command, page, pageSize, token);

            await using var completeQuery = new NpgsqlCommand("""
                SELECT EXISTS (SELECT FROM waitlist_events WHERE waitlist_id = @id AND occurred_at <= @asOf AND event_type = 'CREATED')
                """, transaction.Connection, transaction);
            BindEvents(completeQuery, id, asOf);
            var complete = await completeQuery.ExecuteScalarAsync(token) is true;
            return new AnalyticsEvents(Metadata(asOf), id, complete, rows.Total, page, pageSize, rows.Items);
        }, ct);

    private static void BindEvents(NpgsqlCommand command, Guid id, DateTimeOffset asOf)
    {
        command.Bind("id", NpgsqlDbType.Uuid, id);
        command.Bind("asOf", NpgsqlDbType.TimestampTz, asOf);
    }

    private static NpgsqlCommand PageCommand(NpgsqlTransaction transaction, string cte, string matching, string order)
    {
        var prefix = cte.Length == 0 ? "WITH " : cte + ", ";
        var sql = $"""
            {prefix} matching AS ({matching}),
            paged AS (SELECT * FROM matching ORDER BY {order} LIMIT @limit OFFSET @offset)
            SELECT CASE WHEN paged.id IS NOT NULL THEN to_jsonb(paged)::text END, tally.total
            FROM (SELECT count(*) AS total FROM matching) tally
            LEFT JOIN paged ON true ORDER BY {order}
            """;
        return new(sql, transaction.Connection, transaction);
    }

    private static async Task<PageResult<JsonElement>> ReadPageAsync(NpgsqlCommand command, int page, int pageSize, CancellationToken ct)
    {
        var result = await command.ReadPageAsync(page, pageSize,
            reader => JsonSerializer.Deserialize<JsonElement>(reader.GetString(0)), ct);
        AnalyticsProjection.Safe(result.Data!.Total);
        return result.Data;
    }

    private static void ValidatePage(int page, int pageSize)
    {
        if (!ApiQuery.ValidPage(page, pageSize) || page > 1_000_000) throw new AnalyticsFailure("A0400", null);
    }
}
