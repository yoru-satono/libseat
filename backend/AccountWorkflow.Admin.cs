using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed record AdminUserResponse(Guid Id, string UserNo, string RealName, string? Email,
    string? Phone, string? Department, string Role, string Status, short FailedLoginCount, short NoShowCount,
    DateTimeOffset? LockedUntil, DateTimeOffset? SuspendedUntil, DateTimeOffset? LastLoginAt,
    DateTimeOffset CreatedAt, DateTimeOffset? EmailVerifiedAt);

public sealed record UpdateUserRequest(string? Role, string? Status, string? NewPassword, bool? ResetNoShowCount);

public sealed record AdminChangeRequestResponse(Guid Id, Guid UserId, string UserNo, string RealName,
    string FieldName, string? OldValue, string NewValue, string Status, string? HandleNote,
    DateTimeOffset CreatedAt, DateTimeOffset? HandledAt);

public sealed record HandleChangeRequest(string? Action, string? HandleNote);

public sealed partial class AccountWorkflow
{
    private const string AdminUserColumns = AuthAccounts.AccountColumns + ", failed_login_count, suspended_until, email_verified_at";
    private const string AdminRequestColumns = """
        r.request_id, r.user_id, u.user_no, u.real_name, r.field_name, r.old_value, r.new_value,
        r.status::text, r.handle_note, r.created_at, r.handled_at
        """;

    internal async Task<ApiResult<PageResult<AdminUserResponse>>> ListUsersAsync(string? keyword, string? role,
        string? status, int page, int size, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"""
            WITH matching AS (
                SELECT * FROM users
                WHERE (@role IS NULL OR role = CAST(@role AS user_role))
                  AND (@status IS NULL OR status = CAST(@status AS user_status))
                  AND (@keyword IS NULL OR lower(user_no) LIKE @keyword OR lower(real_name) LIKE @keyword)
            )
            SELECT {AdminUserColumns}, counts.total
            FROM (SELECT count(*) AS total FROM matching) counts LEFT JOIN (
                SELECT * FROM matching ORDER BY created_at DESC, user_id LIMIT @limit OFFSET @offset
            ) u ON TRUE ORDER BY u.created_at DESC, u.user_id
            """);
        command.Bind("role", NpgsqlDbType.Text, role);
        command.Bind("status", NpgsqlDbType.Text, status);
        command.Bind("keyword", NpgsqlDbType.Text, RequestValidation.IsBlank(keyword) ? null : $"%{keyword.Trim().ToLowerInvariant()}%");
        return await command.ReadPageAsync(page, size, ReadAdminUser, ct);
    }

    internal async Task<ApiResult<AdminUserResponse>> GetUserAsync(Guid id, bool english, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"SELECT {AdminUserColumns} FROM users WHERE user_id = @id");
        command.Bind("id", NpgsqlDbType.Uuid, id);
        var user = await ReadUserAsync(command, ct);
        return user is null ? Failure<AdminUserResponse>("A0410", english) : ApiResult<AdminUserResponse>.Success(user);
    }

    internal async Task<ApiResult<AdminUserResponse>> UpdateUserAsync(AdminActor admin, Guid id, UpdateUserRequest request,
        bool english, CancellationToken ct)
    {
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        await using var lookup = Command(transaction,
            $"SELECT {AdminUserColumns} FROM users WHERE user_id = $1 FOR NO KEY UPDATE", id);
        var before = await ReadUserAsync(lookup, ct);
        if (before is null) return Failure<AdminUserResponse>("A0410", english);

        var after = before;
        if (request.NewPassword is not null || request.Role is not null || request.Status is not null || request.ResetNoShowCount == true)
        {
            if (request.NewPassword is not null && !FitsBcrypt(request.NewPassword)) return Failure<AdminUserResponse>("A0402", english);

            await using var update = new NpgsqlCommand($"""
                UPDATE users SET role = COALESCE(CAST(@role AS user_role), role),
                    status = COALESCE(CAST(@status AS user_status), status),
                    password_hash = COALESCE(@password, password_hash),
                    no_show_count = CASE WHEN @reset THEN 0 ELSE no_show_count END,
                    failed_login_count = CASE WHEN @active THEN 0 ELSE failed_login_count END,
                    locked_until = CASE WHEN @active THEN NULL ELSE locked_until END,
                    suspended_until = CASE WHEN @active THEN NULL ELSE suspended_until END
                WHERE user_id = @id RETURNING {AdminUserColumns}
                """, connection, transaction);
            update.Bind("id", NpgsqlDbType.Uuid, id);
            update.Bind("role", NpgsqlDbType.Text, request.Role);
            update.Bind("status", NpgsqlDbType.Text, request.Status);
            update.Bind("password", NpgsqlDbType.Text, request.NewPassword is { } password ? HashPassword(password) : null);
            update.Bind("active", NpgsqlDbType.Boolean, request.Status == "ACTIVE");
            update.Bind("reset", NpgsqlDbType.Boolean, request.ResetNoShowCount == true);
            after = (await ReadUserAsync(update, ct))!;
        }

        await admin.AuditAsync(transaction, "UPDATE_USER", "user", id.ToString(),
            new
            {
                before = new { role = before.Role, status = before.Status, noShowCount = before.NoShowCount },
                after = new { role = after.Role, status = after.Status, noShowCount = after.NoShowCount }
            }, ct);
        await transaction.CommitAsync(ct);
        return ApiResult<AdminUserResponse>.Success(after);
    }

    internal async Task<ApiResult<PageResult<AdminChangeRequestResponse>>> ListPendingRequestsAsync(int page, int size, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"""
            WITH pending AS (SELECT * FROM user_change_requests WHERE status = 'PENDING')
            SELECT {AdminRequestColumns}, counts.total
            FROM (SELECT count(*) AS total FROM pending) counts LEFT JOIN (
                SELECT * FROM pending ORDER BY created_at DESC, request_id LIMIT @limit OFFSET @offset
            ) r ON TRUE LEFT JOIN users u ON u.user_id = r.user_id
            ORDER BY r.created_at DESC, r.request_id
            """);
        return await command.ReadPageAsync(page, size, ReadAdminRequest, ct);
    }

    internal async Task<ApiResult<AdminChangeRequestResponse>> ReviewAsync(AdminActor admin, Guid id, HandleChangeRequest request,
        bool english, CancellationToken ct)
    {
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        await using var lookup = Command(transaction, "SELECT user_id FROM user_change_requests WHERE request_id = $1", id);
        if (await lookup.ExecuteScalarAsync(ct) is not Guid userId) return MissingRequest(english);
        await using var applicant = Command(transaction, "SELECT user_id FROM users WHERE user_id = $1 FOR NO KEY UPDATE", userId);
        if (await applicant.ExecuteScalarAsync(ct) is null) return MissingRequest(english);

        await using var locked = Command(transaction, $"""
            SELECT {AdminRequestColumns}
            FROM user_change_requests r JOIN users u ON u.user_id = r.user_id
            WHERE r.request_id = $1 FOR UPDATE OF r
            """, id);
        AdminChangeRequestResponse item;
        await using (var reader = await locked.ExecuteReaderAsync(ct))
        {
            if (!await reader.ReadAsync(ct)) return MissingRequest(english);
            item = ReadAdminRequest(reader);
        }

        if (item.Status != "PENDING")
            return ApiResult<AdminChangeRequestResponse>.Failure("A0400", english ? "This request has already been reviewed" : "该申请已处理");

        if (request.Action == "APPROVED")
        {
            var (column, maxLength) = EditableField(item.FieldName);
            if (RequestValidation.IsBlank(item.NewValue) || item.NewValue.Length > maxLength)
                return InvalidFieldValue<AdminChangeRequestResponse>(english);
            if (item.FieldName == "userNo")
            {
                await using var duplicate = Command(transaction, "SELECT EXISTS (SELECT FROM users WHERE user_no = $1)", item.NewValue);
                if ((bool)(await duplicate.ExecuteScalarAsync(ct))!)
                    return Failure<AdminChangeRequestResponse>("A0500", english);
            }
            try
            {
                await ExecuteAsync(transaction, $"UPDATE users SET {column} = $2 WHERE user_id = $1", ct, userId, item.NewValue);
            }
            catch (PostgresException error) when (Unique(error, UserNumberConstraint))
            {
                return Failure<AdminChangeRequestResponse>("A0500", english);
            }
        }

        await using var update = Command(transaction, $"""
            WITH r AS (
                UPDATE user_change_requests SET status = CAST($2 AS change_req_status), handled_by = $3,
                    handle_note = $4, handled_at = $5 WHERE request_id = $1 RETURNING *
            )
            SELECT {AdminRequestColumns} FROM r JOIN users u ON u.user_id = r.user_id
            """, id, request.Action!, admin.Id, OptionalText(request.HandleNote), Timestamp());
        await using (var reader = await update.ExecuteReaderAsync(ct))
        {
            await reader.ReadAsync(ct);
            item = ReadAdminRequest(reader);
        }
        await admin.AuditAsync(transaction, "HANDLE_CHANGE_REQUEST", "change_request", id.ToString(),
            new { field = item.FieldName, action = item.Status, oldValue = item.OldValue ?? "", newValue = item.NewValue }, ct);
        await transaction.CommitAsync(ct);
        return ApiResult<AdminChangeRequestResponse>.Success(item);
    }

    private static ApiResult<AdminChangeRequestResponse> MissingRequest(bool english) =>
        ApiResult<AdminChangeRequestResponse>.Failure("A0410", english ? "Request not found" : "申请不存在");

    private static async Task<AdminUserResponse?> ReadUserAsync(NpgsqlCommand command, CancellationToken ct)
    {
        await using var reader = await command.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct) ? ReadAdminUser(reader) : null;
    }

    private static AdminUserResponse ReadAdminUser(NpgsqlDataReader reader)
    {
        var account = AuthAccounts.ReadAccount(reader);
        var user = account.Profile;
        return new(user.Id, user.UserNo, user.RealName, user.Email, user.Phone, user.Department, user.Role, user.Status,
            reader.GetInt16(13), user.NoShowCount, account.LockedUntil, AuthAccounts.ReadTime(reader, 14),
            user.LastLoginAt, user.CreatedAt, AuthAccounts.ReadTime(reader, 15));
    }

    private static AdminChangeRequestResponse ReadAdminRequest(NpgsqlDataReader reader) =>
        new(reader.GetGuid(0), reader.GetGuid(1), reader.GetString(2), reader.GetString(3), reader.GetString(4),
            Text(reader, 5), reader.GetString(6), reader.GetString(7), Text(reader, 8),
            reader.GetFieldValue<DateTimeOffset>(9), AuthAccounts.ReadTime(reader, 10));
}
