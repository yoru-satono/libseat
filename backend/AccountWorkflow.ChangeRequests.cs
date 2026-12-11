using Npgsql;

namespace LibSeat.Api;

public sealed record ChangeRequestResponse(Guid Id, string FieldName, string? OldValue, string NewValue, string Status,
    string? HandleNote, DateTimeOffset CreatedAt, DateTimeOffset? HandledAt);

public sealed partial class AccountWorkflow
{
    private const string ChangeRequestColumns = """
        request_id, field_name, old_value, new_value, status::text, handle_note, created_at, handled_at
        """;

    internal async Task<ApiResult<ChangeRequestResponse>> CreateChangeRequestAsync(Guid id, string field, string value,
        bool english, CancellationToken ct)
    {
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        var user = await LockAsync(transaction, id, ct);
        if (user is null) return Failure<ChangeRequestResponse>("A0410", english);
        var profile = user.Account.Profile;
        var oldValue = field switch
        {
            "userNo" => profile.UserNo,
            "realName" => profile.RealName,
            "department" => profile.Department,
            _ => null
        };
        var (_, maxLength) = EditableField(field);
        if (maxLength == 0)
            return ApiResult<ChangeRequestResponse>.Failure("A0402",
                (english ? "This field cannot be edited: " : "不支持修改该字段：") + field);

        await using var pending = Command(transaction, """
            SELECT EXISTS (SELECT FROM user_change_requests WHERE user_id = $1 AND field_name = $2 AND status = 'PENDING')
            """, id, field);
        if ((bool)(await pending.ExecuteScalarAsync(ct))!) return AlreadyPending(english);
        if (value.Length > maxLength)
            return InvalidFieldValue<ChangeRequestResponse>(english);

        await using var insert = Command(transaction, $"""
            INSERT INTO user_change_requests (user_id, field_name, old_value, new_value)
            VALUES ($1, $2, $3, $4)
            ON CONFLICT (user_id, field_name) WHERE status = 'PENDING' DO NOTHING
            RETURNING {ChangeRequestColumns}
            """, id, field, OptionalText(oldValue), value);
        ChangeRequestResponse item;
        await using (var reader = await insert.ExecuteReaderAsync(ct))
        {
            if (!await reader.ReadAsync(ct)) return AlreadyPending(english);
            item = ReadChangeRequest(reader);
        }
        await transaction.CommitAsync(ct);
        return ApiResult<ChangeRequestResponse>.Success(item);
    }

    internal async Task<ApiResult<PageResult<ChangeRequestResponse>>> ListChangeRequestsAsync(Guid id, int page,
        int size, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"""
            WITH owned AS (SELECT * FROM user_change_requests WHERE user_id = $1),
            paged AS (SELECT * FROM owned ORDER BY created_at DESC, request_id DESC LIMIT $2 OFFSET $3)
            SELECT {ChangeRequestColumns}, total FROM (SELECT count(*) AS total FROM owned) tally
            LEFT JOIN paged ON TRUE ORDER BY created_at DESC, request_id DESC
            """);
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = id });
        command.Parameters.Add(new NpgsqlParameter<int> { TypedValue = size });
        command.Parameters.Add(new NpgsqlParameter<long> { TypedValue = ((long)page - 1) * size });
        var items = new List<ChangeRequestResponse>();
        long total = 0;
        await using var reader = await command.ExecuteReaderAsync(ct);
        while (await reader.ReadAsync(ct))
        {
            total = reader.GetInt64(8);
            if (!reader.IsDBNull(0)) items.Add(ReadChangeRequest(reader));
        }
        return ApiResult<PageResult<ChangeRequestResponse>>.Success(new(items, total, page, size, (total + size - 1) / size));
    }

    private static ChangeRequestResponse ReadChangeRequest(NpgsqlDataReader reader) =>
        new(reader.GetGuid(0), reader.GetString(1), Text(reader, 2), reader.GetString(3), reader.GetString(4),
            Text(reader, 5), reader.GetFieldValue<DateTimeOffset>(6),
            reader.IsDBNull(7) ? null : reader.GetFieldValue<DateTimeOffset>(7));

    private static (string Column, int MaxLength) EditableField(string field) => field switch
    {
        "userNo" => ("user_no", 20),
        "realName" => ("real_name", 50),
        "department" => ("department", 100),
        _ => ("", 0)
    };

    private static ApiResult<T> InvalidFieldValue<T>(bool english) where T : class =>
        ApiResult<T>.Failure("A0400", english ? "Invalid field length or value" : "字段长度或内容不合法");

    private static ApiResult<ChangeRequestResponse> AlreadyPending(bool english) =>
        ApiResult<ChangeRequestResponse>.Failure("A0400", english
            ? "There is already a pending request for this field." : "该字段已有待审核申请")
        with { Reason = "CHANGE_REQUEST_ALREADY_PENDING" };
}
