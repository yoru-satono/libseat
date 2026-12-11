using System.Globalization;
using System.Text.Json;
using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed record AuditLogResponse(long Id, Guid AdminId, string AdminName, string ActionType,
    string TargetType, string TargetId, JsonElement? Detail, string? IpAddress, DateTimeOffset CreatedAt);

internal sealed record AdminActor(Guid Id, string? IpAddress)
{
    internal static AdminActor From(HttpContext context)
    {
        var address = context.Connection.RemoteIpAddress;
        if (address?.IsIPv4MappedToIPv6 == true) address = address.MapToIPv4();
        return new(JwtAuthentication.CurrentProfile(context).Id, address?.ToString());
    }

    internal async Task AuditAsync(NpgsqlTransaction transaction, string action, string target, string id, object detail,
        CancellationToken ct)
    {
        await using var command = new NpgsqlCommand("""
            INSERT INTO audit_logs (admin_id, action_type, target_type, target_id, detail, ip_address)
            VALUES (@admin, @action, @target, @id, @detail, @ip)
            """, transaction.Connection, transaction);
        command.Bind("admin", NpgsqlDbType.Uuid, Id);
        command.Bind("action", NpgsqlDbType.Text, action);
        command.Bind("target", NpgsqlDbType.Text, target);
        command.Bind("id", NpgsqlDbType.Text, id);
        command.Bind("detail", NpgsqlDbType.Jsonb, JsonSerializer.Serialize(detail));
        command.Bind("ip", NpgsqlDbType.Text, IpAddress);
        await command.ExecuteNonQueryAsync(ct);
    }
}

internal static class AdminAudit
{
    private static readonly string[] TimestampFormats =
        ["yyyy-MM-dd'T'HH:mmK", "yyyy-MM-dd'T'HH:mm:ssK", "yyyy-MM-dd'T'HH:mm:ss.FFFFFFFK"];

    internal static bool TryBoundary(string? value, bool end, out DateTimeOffset? boundary, out bool exclusive)
    {
        boundary = null;
        exclusive = false;
        if (value is null) return true;
        if (value.Length == 10)
        {
            if (!ApiQuery.TryOptionalDate(value, out var date) || (end && date == DateOnly.MaxValue)) return false;
            var day = date!.Value.ToDateTime(TimeOnly.MinValue);
            boundary = ReservationService.AtBusinessTime(end ? day.AddDays(1) : day).ToUniversalTime();
            exclusive = end;
            return true;
        }

        if (!DateTimeOffset.TryParseExact(value, TimestampFormats, CultureInfo.InvariantCulture, DateTimeStyles.None, out var time) ||
            (!value.EndsWith('Z') && value.LastIndexOfAny(['+', '-']) <= 10))
            return false;
        boundary = time.ToUniversalTime();
        return true;
    }

    internal static async Task<ApiResult<PageResult<AuditLogResponse>>> ListAsync(NpgsqlDataSource dataSource,
        Guid? adminId, string? targetType, string? targetId, DateTimeOffset? from, DateTimeOffset? to, bool exclusive,
        int page, int size, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand("""
            WITH matching AS (
                SELECT a.* FROM audit_logs a
                WHERE (@admin IS NULL OR a.admin_id = @admin)
                    AND (@type IS NULL OR a.target_type = @type)
                    AND (@target IS NULL OR a.target_id = @target)
                    AND (@from IS NULL OR a.created_at >= @from)
                    AND (@to IS NULL OR CASE WHEN @exclusive THEN a.created_at < @to ELSE a.created_at <= @to END)
            )
            SELECT a.log_id, a.admin_id, u.real_name, a.action_type, a.target_type, a.target_id, a.detail, a.ip_address, a.created_at, counts.total
            FROM (SELECT count(*) AS total FROM matching) counts LEFT JOIN (
                SELECT * FROM matching ORDER BY created_at DESC, log_id DESC LIMIT @limit OFFSET @offset
            ) a ON TRUE LEFT JOIN users u ON u.user_id = a.admin_id
            ORDER BY a.created_at DESC, a.log_id DESC
            """);
        command.Bind("admin", NpgsqlDbType.Uuid, adminId);
        command.Bind("type", NpgsqlDbType.Text, targetType?.ToLowerInvariant());
        command.Bind("target", NpgsqlDbType.Text, targetId);
        command.Bind("from", NpgsqlDbType.TimestampTz, from);
        command.Bind("to", NpgsqlDbType.TimestampTz, to);
        command.Bind("exclusive", NpgsqlDbType.Boolean, exclusive);
        return await command.ReadPageAsync(page, size, ReadLog, ct);
    }

    private static AuditLogResponse ReadLog(NpgsqlDataReader reader) =>
        new(reader.GetInt64(0), reader.GetGuid(1), reader.GetString(2), reader.GetString(3), reader.GetString(4),
            reader.GetString(5), reader.IsDBNull(6) ? null : JsonSerializer.Deserialize<JsonElement>(reader.GetString(6)),
            reader.IsDBNull(7) ? null : reader.GetString(7), reader.GetFieldValue<DateTimeOffset>(8));
}
