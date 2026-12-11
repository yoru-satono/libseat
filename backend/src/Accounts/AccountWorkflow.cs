using System.Security.Cryptography;
using System.Text;
using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed partial class AccountWorkflow(NpgsqlDataSource dataSource, AccountMail mail, TimeProvider clock)
{
    private const string UserNumberConstraint = "users_user_no_key";
    private const string EmailConstraint = "users_email_key";
    private sealed record LockedAccount(AuthAccount Account, string PasswordHash, string? PendingEmail);
    private sealed record EmailToken(Guid Id, Guid UserId, string Type, string? TargetEmail, DateTimeOffset ExpiresAt, bool Used)
    {
        internal string? Error(EmailTokenType expected, DateTimeOffset now) =>
            Used || Type != expected.ToString() ? "A0202" : ExpiresAt < now ? "A0201" : null;
    }

    internal async Task<ApiResult<object>> RegisterAsync(RegisterAccountRequest request, bool english, CancellationToken ct)
    {
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        await using var duplicates = Command(transaction, """
            SELECT EXISTS (SELECT FROM users WHERE user_no = $1), EXISTS (SELECT FROM users WHERE email = $2)
            """, request.UserNo!, request.Email!);
        await using (var reader = await duplicates.ExecuteReaderAsync(ct))
        {
            await reader.ReadAsync(ct);
            if (reader.GetBoolean(0)) return Failure<object>("A0500", english);
            if (reader.GetBoolean(1)) return Failure<object>("A0501", english);
        }

        if (!FitsBcrypt(request.Password!)) return Failure<object>("A0402", english);
        try
        {
            await using var insert = Command(transaction, """
                INSERT INTO users (user_no, real_name, password_hash, email, phone, department)
                VALUES ($1, $2, $3, $4, $5, $6) RETURNING user_id
                """, request.UserNo!, request.RealName!, HashPassword(request.Password!), request.Email!,
                OptionalText(request.Phone), OptionalText(request.Department));
            var userId = (Guid)(await insert.ExecuteScalarAsync(ct))!;
            if (!await TryIssueAsync(transaction, EmailTokenType.ACTIVATION, userId, request.Email!, request.RealName!,
                    english, ct))
                return Failure<object>("C0001", english);
            await transaction.CommitAsync(ct);
            return ApiResult<object>.Success(null);
        }
        catch (PostgresException error) when (Unique(error, UserNumberConstraint) || Unique(error, EmailConstraint))
        {
            return Failure<object>(error.ConstraintName == UserNumberConstraint ? "A0500" : "A0501", english);
        }
    }

    internal async Task<ApiResult<object>> RequestResetAsync(string email, bool english, CancellationToken ct)
    {
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        await using var lookup = Command(transaction, """
            SELECT user_id, real_name, preferred_locale FROM users WHERE email = $1 FOR UPDATE
            """, email);
        Guid id;
        string name;
        await using (var reader = await lookup.ExecuteReaderAsync(ct))
        {
            if (!await reader.ReadAsync(ct))
                return ApiResult<object>.Success(null);
            id = reader.GetGuid(0);
            name = reader.GetString(1);
            english = MailEnglish(Text(reader, 2), english);
        }

        // Keep the response identical for registered and unknown addresses during SMTP outages.
        if (await TryIssueAsync(transaction, EmailTokenType.PASSWORD_RESET, id, email, name, english, ct))
            await transaction.CommitAsync(ct);
        return ApiResult<object>.Success(null);
    }

    internal async Task<ApiResult<object>> ConsumeAsync(string value, EmailTokenType type, string? newPassword,
        bool english, CancellationToken ct)
    {
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        var token = await ReadTokenAsync(transaction, value, false, ct);
        if (token is null) return Failure<object>("A0202", english);
        if (token.Error(type, Timestamp()) is { } initialError) return Failure<object>(initialError, english);

        // Profile updates and all consumers acquire the user lock before writing tokens.
        var user = await LockAsync(transaction, token.UserId, ct);
        if (user is null) return Failure<object>("A0202", english);
        token = await ReadTokenAsync(transaction, value, true, ct);
        if (token is null) return Failure<object>("A0202", english);
        var now = Timestamp();
        if (token.Error(type, now) is { } tokenError) return Failure<object>(tokenError, english);

        try
        {
            switch (type)
            {
                case EmailTokenType.ACTIVATION:
                    if (user.Account.Profile.Status == "LOCKED" || user.Account.LockedUntil > now)
                        return Failure<object>("A0601", english);
                    await ExecuteAsync(transaction, """
                        UPDATE users SET status = CASE WHEN status = 'INACTIVE' THEN 'ACTIVE'::user_status ELSE status END,
                            email_verified_at = COALESCE(email_verified_at, $2)
                        WHERE user_id = $1
                        """, ct, token.UserId, now);
                    break;
                case EmailTokenType.PASSWORD_RESET:
                    if (!FitsBcrypt(newPassword!)) return Failure<object>("A0402", english);
                    await ExecuteAsync(transaction, "UPDATE users SET password_hash = $2 WHERE user_id = $1",
                        ct, token.UserId, HashPassword(newPassword!));
                    break;
                case EmailTokenType.EMAIL_CHANGE:
                    if (token.TargetEmail is null || token.TargetEmail != user.PendingEmail)
                        return Failure<object>("A0202", english);
                    if (await EmailExistsAsync(transaction, token.TargetEmail, ct))
                        return Failure<object>("A0501", english);
                    await ExecuteAsync(transaction, """
                        UPDATE users SET email = $2, pending_email = NULL, email_verified_at = $3 WHERE user_id = $1
                        """, ct, token.UserId, token.TargetEmail, now);
                    break;
            }

            await ExecuteAsync(transaction, "UPDATE email_tokens SET used_at = $2 WHERE token_id = $1", ct, token.Id, now);
            await transaction.CommitAsync(ct);
            return ApiResult<object>.Success(null);
        }
        catch (PostgresException error) when (Unique(error, EmailConstraint))
        {
            return Failure<object>("A0501", english);
        }
    }

    internal async Task<ApiResult<UserProfileResponse>> UpdateProfileAsync(Guid id, UpdateProfileRequest request,
        bool english, CancellationToken ct)
    {
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        var user = await LockAsync(transaction, id, ct);
        if (user is null) return Failure<UserProfileResponse>("A0410", english);
        var profile = user.Account.Profile;
        var newEmail = request.Email != profile.Email ? request.Email : null;
        if (newEmail is not null && await EmailExistsAsync(transaction, newEmail, ct))
            return Failure<UserProfileResponse>("A0501", english);

        string? passwordHash = null;
        if (request.NewPassword is { } password)
        {
            if (request.OldPassword is null || !BCrypt.Net.BCrypt.Verify(request.OldPassword, user.PasswordHash))
                return Failure<UserProfileResponse>("A0600", english);
            if (!FitsBcrypt(password)) return Failure<UserProfileResponse>("A0402", english);
            passwordHash = HashPassword(password);
        }

        if (newEmail is null && request.Phone is null && request.PreferredLocale is null && passwordHash is null)
            return ApiResult<UserProfileResponse>.Success(profile);

        await ExecuteAsync(transaction, """
            UPDATE users SET phone = COALESCE($2, phone), preferred_locale = COALESCE($3, preferred_locale),
                password_hash = COALESCE($4, password_hash), pending_email = COALESCE($5, pending_email)
            WHERE user_id = $1
            """, ct, id, OptionalText(request.Phone), OptionalText(request.PreferredLocale),
            OptionalText(passwordHash), OptionalText(newEmail));

        var locale = request.PreferredLocale ?? profile.PreferredLocale;
        if (newEmail is not null)
        {
            await ExecuteAsync(transaction, """
                UPDATE email_tokens SET used_at = $2 WHERE user_id = $1 AND type = 'EMAIL_CHANGE' AND used_at IS NULL
                """, ct, id, Timestamp());
            if (!await TryIssueAsync(transaction, EmailTokenType.EMAIL_CHANGE, id, newEmail, profile.RealName,
                    MailEnglish(locale, english), ct))
                return Failure<UserProfileResponse>("C0001", english);
        }

        await transaction.CommitAsync(ct);
        return ApiResult<UserProfileResponse>.Success(profile with
        {
            Phone = request.Phone ?? profile.Phone,
            PreferredLocale = locale
        });
    }

    private async Task<bool> TryIssueAsync(NpgsqlTransaction transaction, EmailTokenType type, Guid userId, string email,
        string name, bool english, CancellationToken ct)
    {
        var token = Convert.ToBase64String(RandomNumberGenerator.GetBytes(48)).Replace('+', '-').Replace('/', '_');
        await ExecuteAsync(transaction, """
            INSERT INTO email_tokens (user_id, token, type, expires_at, target_email)
            VALUES ($1, $2, $3::token_type, $4, $5)
            """, ct, userId, token, type.ToString(), Timestamp().AddHours(mail.TokenExpiryHours),
            OptionalText(type == EmailTokenType.EMAIL_CHANGE ? email : null));
        return await mail.TrySendAsync(type, email, name, token, english, ct);
    }

    private static async Task<EmailToken?> ReadTokenAsync(NpgsqlTransaction transaction, string value, bool locked,
        CancellationToken ct)
    {
        const string query = """
            SELECT token_id, user_id, type::text, target_email, expires_at, used_at IS NOT NULL
            FROM email_tokens WHERE token = $1::bpchar
            """;
        await using var command = Command(transaction, locked ? query + " FOR UPDATE" : query, value);
        await using var reader = await command.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct)
            ? new(reader.GetGuid(0), reader.GetGuid(1), reader.GetString(2), Text(reader, 3),
                reader.GetFieldValue<DateTimeOffset>(4), reader.GetBoolean(5))
            : null;
    }

    private static async Task<LockedAccount?> LockAsync(NpgsqlTransaction transaction, Guid id, CancellationToken ct)
    {
        await using var command = Command(transaction, $"""
            SELECT {AuthAccounts.AccountColumns}, password_hash, pending_email FROM users WHERE user_id = $1 FOR UPDATE
            """, id);
        await using var reader = await command.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct)
            ? new(AuthAccounts.ReadAccount(reader), reader.GetString(13), Text(reader, 14))
            : null;
    }

    private static async Task<bool> EmailExistsAsync(NpgsqlTransaction transaction, string email, CancellationToken ct)
    {
        await using var command = Command(transaction, "SELECT EXISTS (SELECT FROM users WHERE email = $1)", email);
        return (bool)(await command.ExecuteScalarAsync(ct))!;
    }

    private static NpgsqlCommand Command(NpgsqlTransaction transaction, string sql, params object[] values)
    {
        var command = new NpgsqlCommand(sql, transaction.Connection, transaction);
        foreach (var value in values)
            command.Parameters.Add(value as NpgsqlParameter ?? new NpgsqlParameter { Value = value });
        return command;
    }

    private static async Task ExecuteAsync(NpgsqlTransaction transaction, string sql, CancellationToken ct, params object[] values)
    {
        await using var command = Command(transaction, sql, values);
        await command.ExecuteNonQueryAsync(ct);
    }

    private static NpgsqlParameter OptionalText(string? value) => new()
    {
        NpgsqlDbType = NpgsqlDbType.Text,
        Value = (object?)value ?? DBNull.Value
    };

    private static string? Text(NpgsqlDataReader reader, int index) => reader.IsDBNull(index) ? null : reader.GetString(index);
    private DateTimeOffset Timestamp()
    {
        var now = clock.GetUtcNow();
        return now.AddTicks(-(now.Ticks % TimeSpan.TicksPerMicrosecond));
    }

    private static bool Unique(PostgresException error, string constraint) =>
        error.SqlState == PostgresErrorCodes.UniqueViolation && error.ConstraintName == constraint;
    private static bool MailEnglish(string? locale, bool requestEnglish) => locale is null ? requestEnglish : locale == "en-US";
    private static bool FitsBcrypt(string password) => Encoding.UTF8.GetByteCount(password) <= 72;
    private static string HashPassword(string password) => BCrypt.Net.BCrypt.HashPassword(password, workFactor: 10);

    private static ApiResult<T> Failure<T>(string code, bool english) where T : class => code switch
    {
        "A0402" => ApiResult<T>.Failure(code, english ? "Invalid request format" : "参数格式错误"),
        "A0410" => ApiResult<T>.Failure(code, english ? "Resource not found" : "资源不存在"),
        "A0500" => ApiResult<T>.Failure(code, english ? "This student or staff ID already exists" : "学号/工号已存在"),
        "A0501" => ApiResult<T>.Failure(code, english ? "This email address is already registered" : "邮箱已被注册"),
        "C0001" => ApiResult<T>.Failure(code, english ? "Internal server error" : "服务器内部错误"),
        _ => ApiResult<T>.AuthFailure(code, english)
    };
}
