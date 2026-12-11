using System.Globalization;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed record SystemRulesResponse(long Id, Guid? LibraryId, string? LibraryName, TimeOnly OpenTimeStart, TimeOnly OpenTimeEnd,
    short AdvanceDaysMax, short SingleMinMinutes, short SingleMaxHours, short DailyMaxHours, short CheckinEarlyMinutes,
    short CheckinLateMinutes, short NoShowThreshold, short SuspendDays, DateTimeOffset UpdatedAt);

public sealed record UpdateSystemRulesRequest(string? OpenTimeStart, string? OpenTimeEnd, short? AdvanceDaysMax, short? SingleMinMinutes,
    short? SingleMaxHours, short? DailyMaxHours, short? CheckinEarlyMinutes, short? CheckinLateMinutes,
    short? NoShowThreshold, short? SuspendDays);

[ApiController]
[Authorize(Roles = "ADMIN")]
[Route("api/v1/admin")]
public sealed class AdminRulesController(NpgsqlDataSource dataSource) : ControllerBase
{
    private const string RuleColumns = """
        r.rule_id, r.library_id, l.name, r.open_time_start, r.open_time_end, r.advance_days_max, r.single_min_minutes,
        r.single_max_hours, r.daily_max_hours, r.checkin_early_minutes, r.checkin_late_minutes, r.no_show_threshold,
        r.suspend_days, r.updated_at
        """;

    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpGet("system-rules")]
    public Task<ApiResult<SystemRulesResponse>> GlobalRules(CancellationToken ct) => ReadRulesAsync(null, ct);

    [HttpPut("system-rules")]
    public Task<ApiResult<SystemRulesResponse>> UpdateGlobalRules(UpdateSystemRulesRequest request, CancellationToken ct) =>
        SaveRulesAsync(null, request, ct);

    [HttpGet("libraries/{id}/system-rules")]
    public async Task<ApiResult<SystemRulesResponse>> LibraryRules(string id, CancellationToken ct) =>
        ApiQuery.TryId(id, out var libraryId) ? await ReadRulesAsync(libraryId, ct) : ApiResult<SystemRulesResponse>.InvalidFormat(Request);

    [HttpPut("libraries/{id}/system-rules")]
    public async Task<ApiResult<SystemRulesResponse>> UpdateLibraryRules(string id, UpdateSystemRulesRequest request, CancellationToken ct) =>
        ApiQuery.TryId(id, out var libraryId) ? await SaveRulesAsync(libraryId, request, ct) : ApiResult<SystemRulesResponse>.InvalidFormat(Request);

    [HttpDelete("libraries/{id}/system-rules")]
    public async Task<ApiResult<object>> DeleteLibraryRules(string id, CancellationToken ct)
    {
        if (!ApiQuery.TryId(id, out var libraryId)) return ApiResult<object>.InvalidFormat(Request);
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        if (!await LockLibraryAsync(transaction, libraryId, ct)) return NotFound<object>();

        await using var command = new NpgsqlCommand("DELETE FROM system_rules WHERE library_id = @library", connection, transaction);
        command.Bind("library", NpgsqlDbType.Uuid, libraryId);
        if (await command.ExecuteNonQueryAsync(ct) == 0) return NotFound<object>();

        await AdminActor.From(HttpContext).AuditAsync(transaction, "DELETE_SYSTEM_RULES", "rule", libraryId.ToString(),
            new Dictionary<string, object>(), ct);
        await transaction.CommitAsync(ct);
        return ApiResult<object>.Success(null);
    }

    private async Task<ApiResult<SystemRulesResponse>> ReadRulesAsync(Guid? id, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"""
            SELECT {RuleColumns}, (@library IS NULL OR EXISTS (SELECT FROM libraries WHERE library_id = @library))
            FROM (SELECT 1) scope LEFT JOIN LATERAL (
                SELECT * FROM system_rules WHERE library_id = @library OR library_id IS NULL
                ORDER BY library_id NULLS LAST, rule_id LIMIT 1
            ) r ON TRUE LEFT JOIN libraries l ON l.library_id = r.library_id
            """);
        command.Bind("library", NpgsqlDbType.Uuid, id);
        await using var reader = await command.ExecuteReaderAsync(ct);
        await reader.ReadAsync(ct);
        if (!reader.GetBoolean(14)) return NotFound<SystemRulesResponse>();
        if (reader.IsDBNull(0))
            return id is null
                ? ApiResult<SystemRulesResponse>.Failure("A0410", English ? "Global rules are not configured" : "全局规则未配置")
                : ApiResult<SystemRulesResponse>.Failure("C0001", English ? "Reservation rules are not configured." : "系统规则未配置");
        return ApiResult<SystemRulesResponse>.Success(ReadRules(reader));
    }

    private async Task<ApiResult<SystemRulesResponse>> SaveRulesAsync(Guid? id, UpdateSystemRulesRequest request, CancellationToken ct)
    {
        var startText = request.OpenTimeStart?.Trim();
        var endText = request.OpenTimeEnd?.Trim();
        var validStart = ApiLocalTime.TryParse(startText, out var start);
        var validEnd = ApiLocalTime.TryParse(endText, out var end);
        if ((!validStart && !string.IsNullOrEmpty(startText)) || (!validEnd && !string.IsNullOrEmpty(endText)))
            return ApiResult<SystemRulesResponse>.InvalidFormat(Request);

        var validation = new RequestValidation(English);
        validation.NotNull("openTimeStart", validStart ? start : null);
        validation.NotNull("openTimeEnd", validEnd ? end : null);
        validation.Range("advanceDaysMax", request.AdvanceDaysMax, 1, 30);
        validation.Range("singleMinMinutes", request.SingleMinMinutes, 15);
        validation.Range("singleMaxHours", request.SingleMaxHours, 1, 12);
        validation.Range("dailyMaxHours", request.DailyMaxHours, 1, 24);
        validation.Range("checkinEarlyMinutes", request.CheckinEarlyMinutes, 0);
        validation.Range("checkinLateMinutes", request.CheckinLateMinutes, 0);
        validation.Range("noShowThreshold", request.NoShowThreshold, 1);
        validation.Range("suspendDays", request.SuspendDays, 1);
        if (validation.Result<SystemRulesResponse>() is { } error) return error;
        if (start >= end || request.SingleMinMinutes > request.SingleMaxHours * 60 || request.SingleMaxHours > request.DailyMaxHours)
            return ApiResult<SystemRulesResponse>.Failure("A0400",
                English ? "Invalid opening hours or duration limits" : "开放时间或时长规则不合理");

        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        if (id is { } library)
        {
            if (!await LockLibraryAsync(transaction, library, ct)) return NotFound<SystemRulesResponse>();
        }
        else
        {
            // A unique library_id permits multiple NULLs. Serialize creation of the global rule.
            await using var gate = new NpgsqlCommand("SELECT pg_advisory_xact_lock(hashtext('libseat.global-rules'), 0)", connection, transaction);
            await gate.ExecuteNonQueryAsync(ct);
        }

        var admin = AdminActor.From(HttpContext);
        await using var command = new NpgsqlCommand($"""
            WITH updated AS (
                UPDATE system_rules SET open_time_start = @start, open_time_end = @end,
                    advance_days_max = @advance, single_min_minutes = @minimum, single_max_hours = @maximum,
                    daily_max_hours = @daily, checkin_early_minutes = @early, checkin_late_minutes = @late,
                    no_show_threshold = @threshold, suspend_days = @suspend, updated_by = @admin
                WHERE rule_id = (
                    SELECT rule_id FROM system_rules WHERE library_id IS NOT DISTINCT FROM @library ORDER BY rule_id LIMIT 1
                ) RETURNING *
            ), inserted AS (
                INSERT INTO system_rules (library_id, open_time_start, open_time_end, advance_days_max, single_min_minutes,
                    single_max_hours, daily_max_hours, checkin_early_minutes, checkin_late_minutes, no_show_threshold,
                    suspend_days, updated_by)
                SELECT @library, @start, @end, @advance, @minimum, @maximum, @daily, @early, @late, @threshold, @suspend, @admin
                WHERE NOT EXISTS (SELECT FROM updated) RETURNING *
            )
            SELECT {RuleColumns}
            FROM (SELECT * FROM updated UNION ALL SELECT * FROM inserted) r
            LEFT JOIN libraries l ON l.library_id = r.library_id
            """, connection, transaction);
        command.Bind("library", NpgsqlDbType.Uuid, id);
        command.Bind("start", NpgsqlDbType.Time, start);
        command.Bind("end", NpgsqlDbType.Time, end);
        command.Bind("advance", NpgsqlDbType.Smallint, request.AdvanceDaysMax);
        command.Bind("minimum", NpgsqlDbType.Smallint, request.SingleMinMinutes);
        command.Bind("maximum", NpgsqlDbType.Smallint, request.SingleMaxHours);
        command.Bind("daily", NpgsqlDbType.Smallint, request.DailyMaxHours);
        command.Bind("early", NpgsqlDbType.Smallint, request.CheckinEarlyMinutes);
        command.Bind("late", NpgsqlDbType.Smallint, request.CheckinLateMinutes);
        command.Bind("threshold", NpgsqlDbType.Smallint, request.NoShowThreshold);
        command.Bind("suspend", NpgsqlDbType.Smallint, request.SuspendDays);
        command.Bind("admin", NpgsqlDbType.Uuid, admin.Id);

        SystemRulesResponse result;
        await using (var reader = await command.ExecuteReaderAsync(ct))
        {
            await reader.ReadAsync(ct);
            result = ReadRules(reader);
        }
        await admin.AuditAsync(transaction, "UPDATE_SYSTEM_RULES", "rule", result.Id.ToString(CultureInfo.InvariantCulture),
            new { openTimeStart = AuditTime(startText!, start), openTimeEnd = AuditTime(endText!, end), advanceDaysMax = result.AdvanceDaysMax,
                  singleMaxHours = result.SingleMaxHours, dailyMaxHours = result.DailyMaxHours }, ct);
        await transaction.CommitAsync(ct);
        return ApiResult<SystemRulesResponse>.Success(result);
    }

    private static async Task<bool> LockLibraryAsync(NpgsqlTransaction transaction, Guid libraryId, CancellationToken ct)
    {
        await using var command = new NpgsqlCommand("SELECT library_id FROM libraries WHERE library_id = @library FOR NO KEY UPDATE",
            transaction.Connection, transaction);
        command.Bind("library", NpgsqlDbType.Uuid, libraryId);
        return await command.ExecuteScalarAsync(ct) is not null;
    }

    private static SystemRulesResponse ReadRules(NpgsqlDataReader reader) =>
        new(reader.GetInt64(0), reader.IsDBNull(1) ? null : reader.GetGuid(1), AuthAccounts.ReadText(reader, 2),
            reader.GetFieldValue<TimeOnly>(3), reader.GetFieldValue<TimeOnly>(4), reader.GetInt16(5), reader.GetInt16(6),
            reader.GetInt16(7), reader.GetInt16(8), reader.GetInt16(9), reader.GetInt16(10), reader.GetInt16(11), reader.GetInt16(12),
            reader.GetFieldValue<DateTimeOffset>(13));

    private static string AuditTime(string text, TimeOnly time)
    {
        var separator = text.IndexOf('.');
        if (separator >= 0)
        {
            var fraction = text[(separator + 1)..].TrimEnd('0');
            if (fraction.Length > 0)
                return text[..(separator + 1)] + fraction.PadRight((fraction.Length + 2) / 3 * 3, '0');
        }
        return time.ToString(time.Second == 0 ? "HH:mm" : "HH:mm:ss", CultureInfo.InvariantCulture);
    }

    private ApiResult<T> NotFound<T>() where T : class => ApiResult<T>.Failure("A0410", English ? "Resource not found" : "资源不存在");
}
