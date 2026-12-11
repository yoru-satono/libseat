using System.Text.Json;
using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed record NotificationResponse(Guid Id, string Type, string Title, string Content, Guid? RelatedId,
    bool IsRead, DateTimeOffset? ReadAt, DateTimeOffset CreatedAt);

public sealed record UnreadCount(long Count);

public sealed class NotificationService(NpgsqlDataSource dataSource, TimeProvider clock)
{
    public async Task<ApiResult<PageResult<NotificationResponse>>> ListAsync(Guid userId, bool? isRead, int page, int size,
        bool english, CancellationToken cancellationToken)
    {
        await using var command = dataSource.CreateCommand("""
            WITH matching AS (
                SELECT * FROM notifications WHERE user_id = $1 AND ($2 IS NULL OR is_read = $2)
            ) SELECT n.notification_id, n.type::text, n.title, n.content, n.related_id, n.is_read, n.read_at, n.created_at,
                     n.template_id, n.template_args::text, totals.total
            FROM (SELECT count(*) AS total FROM matching) totals
            LEFT JOIN (SELECT * FROM matching ORDER BY created_at DESC, notification_id LIMIT $3 OFFSET $4) n ON true
            ORDER BY n.created_at DESC, n.notification_id
            """);
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = userId });
        command.Parameters.Add(new NpgsqlParameter<bool?> { NpgsqlDbType = NpgsqlDbType.Boolean, TypedValue = isRead });
        command.Parameters.Add(new NpgsqlParameter<int> { TypedValue = size });
        command.Parameters.Add(new NpgsqlParameter<long> { TypedValue = (long)(page - 1) * size });

        var items = new List<NotificationResponse>();
        long total = 0;
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        while (await reader.ReadAsync(cancellationToken))
        {
            total = reader.GetInt64(10);
            if (reader.IsDBNull(0)) continue;

            var (title, content) = NotificationText.Render(reader.IsDBNull(8) ? null : reader.GetString(8),
                reader.IsDBNull(9) ? null : reader.GetString(9), reader.GetString(2), reader.GetString(3), english);
            items.Add(new(reader.GetGuid(0), reader.GetString(1), title, content, reader.IsDBNull(4) ? null : reader.GetGuid(4),
                reader.GetBoolean(5), reader.IsDBNull(6) ? null : reader.GetFieldValue<DateTimeOffset>(6), reader.GetFieldValue<DateTimeOffset>(7)));
        }

        return ApiResult<PageResult<NotificationResponse>>.Success(new(items, total, page, size, (total + size - 1) / size));
    }

    public async Task<ApiResult<UnreadCount>> UnreadCountAsync(Guid userId, CancellationToken cancellationToken)
    {
        await using var command = dataSource.CreateCommand("SELECT count(*) FROM notifications WHERE user_id = $1 AND NOT is_read");
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = userId });
        return ApiResult<UnreadCount>.Success(new((long)(await command.ExecuteScalarAsync(cancellationToken))!));
    }

    public Task<ApiResult<object>> MarkReadAsync(Guid userId, Guid id, bool english, CancellationToken cancellationToken) =>
        ChangeOwnedAsync(userId, id, english, markRead: true, cancellationToken);

    public Task<ApiResult<object>> DeleteAsync(Guid userId, Guid id, bool english, CancellationToken cancellationToken) =>
        ChangeOwnedAsync(userId, id, english, markRead: false, cancellationToken);

    public async Task<ApiResult<object>> MarkAllReadAsync(Guid userId, CancellationToken cancellationToken)
    {
        await using var command = dataSource.CreateCommand("UPDATE notifications SET is_read = true, read_at = $2 WHERE user_id = $1 AND NOT is_read");
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = userId });
        command.Parameters.Add(new NpgsqlParameter<DateTimeOffset> { TypedValue = clock.GetUtcNow() });
        await command.ExecuteNonQueryAsync(cancellationToken);
        return ApiResult<object>.Success(null);
    }

    private async Task<ApiResult<object>> ChangeOwnedAsync(Guid userId, Guid id, bool english, bool markRead,
        CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        await using var transaction = await connection.BeginTransactionAsync(cancellationToken);
        await using var owner = new NpgsqlCommand("SELECT user_id FROM notifications WHERE notification_id = $1 FOR UPDATE", connection, transaction);
        owner.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = id });
        if (await owner.ExecuteScalarAsync(cancellationToken) is not Guid actualOwner)
            return ApiResult<object>.Failure("A0410", english ? "Resource not found" : "资源不存在");
        if (actualOwner != userId) return ApiResult<object>.AuthFailure("A0301", english);

        var sql = markRead
            ? "UPDATE notifications SET is_read = true, read_at = $2 WHERE notification_id = $1 AND NOT is_read"
            : "DELETE FROM notifications WHERE notification_id = $1";
        await using var command = new NpgsqlCommand(sql, connection, transaction);
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = id });
        if (markRead) command.Parameters.Add(new NpgsqlParameter<DateTimeOffset> { TypedValue = clock.GetUtcNow() });
        await command.ExecuteNonQueryAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return ApiResult<object>.Success(null);
    }

    internal static async Task WriteAsync(NpgsqlConnection connection, NpgsqlTransaction transaction, Guid userId,
        string type, Guid? relatedId, string? locale, Dictionary<string, string> arguments, CancellationToken cancellationToken,
        string? templateId = null)
    {
        templateId ??= type + ":v1";
        var (title, content) = NotificationText.Prepare(templateId, arguments, locale == "en-US");
        await using var command = new NpgsqlCommand("""
            INSERT INTO notifications (user_id, type, title, content, related_id, template_id, template_args)
            VALUES ($1, CAST($2 AS notification_type), $3, $4, $5, $6, CAST($7 AS jsonb))
            """, connection, transaction);
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = userId });
        command.Parameters.Add(new NpgsqlParameter<string> { TypedValue = type });
        command.Parameters.Add(new NpgsqlParameter<string> { TypedValue = title });
        command.Parameters.Add(new NpgsqlParameter<string> { TypedValue = content });
        command.Parameters.Add(new NpgsqlParameter<Guid?> { NpgsqlDbType = NpgsqlDbType.Uuid, TypedValue = relatedId });
        command.Parameters.Add(new NpgsqlParameter<string> { TypedValue = templateId });
        command.Parameters.Add(new NpgsqlParameter<string> { TypedValue = JsonSerializer.Serialize(arguments) });
        await command.ExecuteNonQueryAsync(cancellationToken);
    }
}
