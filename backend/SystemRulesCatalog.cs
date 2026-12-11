using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

internal static class SystemRulesCatalog
{
    internal const string RuleColumns = """
        r.rule_id, r.library_id, l.name, r.open_time_start, r.open_time_end, r.advance_days_max, r.single_min_minutes,
        r.single_max_hours, r.daily_max_hours, r.checkin_early_minutes, r.checkin_late_minutes, r.no_show_threshold,
        r.suspend_days, r.updated_at
        """;

    internal static async Task<ApiResult<SystemRulesResponse>> ReadRulesAsync(NpgsqlDataSource dataSource, Guid? id,
        bool english, CancellationToken ct)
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
        if (!reader.GetBoolean(14)) return ApiResult<SystemRulesResponse>.Failure("A0410", english ? "Resource not found" : "资源不存在");
        if (reader.IsDBNull(0))
            return id is null
                ? ApiResult<SystemRulesResponse>.Failure("A0410", english ? "Global rules are not configured" : "全局规则未配置")
                : ApiResult<SystemRulesResponse>.Failure("C0001", english ? "Reservation rules are not configured." : "系统规则未配置");
        return ApiResult<SystemRulesResponse>.Success(ReadRules(reader));
    }

    internal static SystemRulesResponse ReadRules(NpgsqlDataReader reader) =>
        new(reader.GetInt64(0), reader.IsDBNull(1) ? null : reader.GetGuid(1), AuthAccounts.ReadText(reader, 2),
            reader.GetFieldValue<TimeOnly>(3), reader.GetFieldValue<TimeOnly>(4), reader.GetInt16(5), reader.GetInt16(6),
            reader.GetInt16(7), reader.GetInt16(8), reader.GetInt16(9), reader.GetInt16(10), reader.GetInt16(11), reader.GetInt16(12),
            reader.GetFieldValue<DateTimeOffset>(13));

}
