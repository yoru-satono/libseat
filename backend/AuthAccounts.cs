using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed record UserProfileResponse(
    Guid Id, string UserNo, string RealName, string? Email, string? Phone, string? Department,
    string Role, string Status, short NoShowCount, DateTimeOffset? LastLoginAt, DateTimeOffset CreatedAt,
    string? PreferredLocale);

public sealed record AuthAccount(UserProfileResponse Profile, DateTimeOffset? LockedUntil)
{
    public string? LoginError(DateTimeOffset now) => LoginError(Profile.Status, LockedUntil, now);

    internal static string? LoginError(string status, DateTimeOffset? lockedUntil, DateTimeOffset now)
    {
        if (status == "INACTIVE")
        {
            return "A0603";
        }

        return status == "LOCKED" || lockedUntil > now ? "A0601" : null;
    }
}

public sealed class AuthAccounts(NpgsqlDataSource dataSource)
{
    private const int MaxFailedAttempts = 5;
    private const int LockMinutes = 30;
    internal const string AccountColumns = """
        user_id, user_no, real_name, email, phone, department, role::text, status::text,
        no_show_count, last_login_at, created_at, preferred_locale, locked_until
        """;

    public async Task<AuthAccount?> FindAsync(Guid id, CancellationToken cancellationToken)
    {
        await using var command = dataSource.CreateCommand($"SELECT {AccountColumns} FROM users WHERE user_id = $1");
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = id });
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        return await reader.ReadAsync(cancellationToken) ? ReadAccount(reader) : null;
    }

    public async Task<(AuthAccount? Account, string? Error)> LoginAsync(
        string userNo, string password, CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        await using var transaction = await connection.BeginTransactionAsync(cancellationToken);
        await using var lookup = new NpgsqlCommand(
            $"SELECT {AccountColumns}, password_hash, failed_login_count FROM users WHERE user_no = $1 FOR UPDATE",
            connection, transaction);
        lookup.Parameters.Add(new NpgsqlParameter<string> { TypedValue = userNo });

        AuthAccount account;
        string passwordHash;
        short previousFailures;
        await using (var reader = await lookup.ExecuteReaderAsync(cancellationToken))
        {
            if (!await reader.ReadAsync(cancellationToken))
            {
                return (null, "A0600");
            }

            account = ReadAccount(reader);
            passwordHash = reader.GetString(13);
            previousFailures = reader.GetInt16(14);
        }

        var now = DateTimeOffset.UtcNow;
        if (account.LoginError(now) is { } accountError)
        {
            return (null, accountError);
        }

        if (!BCrypt.Net.BCrypt.Verify(password, passwordHash))
        {
            var failures = previousFailures + 1;
            DateTimeOffset? lockedUntil = null;
            if (failures >= MaxFailedAttempts)
            {
                failures = 0;
                lockedUntil = now.AddMinutes(LockMinutes);
                await InsertLockNotificationAsync(connection, transaction, account.Profile, cancellationToken);
            }

            await using var failure = new NpgsqlCommand("""
                UPDATE users SET failed_login_count = $1, locked_until = $2 WHERE user_id = $3
                """, connection, transaction);
            failure.Parameters.Add(new NpgsqlParameter<short> { TypedValue = (short)failures });
            failure.Parameters.Add(new NpgsqlParameter<DateTimeOffset?> { NpgsqlDbType = NpgsqlDbType.TimestampTz, TypedValue = lockedUntil });
            failure.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = account.Profile.Id });
            await failure.ExecuteNonQueryAsync(cancellationToken);
            await transaction.CommitAsync(cancellationToken);
            return (null, "A0600");
        }

        await using var success = new NpgsqlCommand("""
            UPDATE users SET failed_login_count = 0, locked_until = NULL, last_login_at = $1 WHERE user_id = $2
            """, connection, transaction);
        success.Parameters.Add(new NpgsqlParameter<DateTimeOffset> { TypedValue = now });
        success.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = account.Profile.Id });
        await success.ExecuteNonQueryAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return (account, null);
    }

    internal static AuthAccount ReadAccount(NpgsqlDataReader reader)
    {
        var profile = new UserProfileResponse(
            reader.GetGuid(0), reader.GetString(1), reader.GetString(2),
            ReadText(reader, 3), ReadText(reader, 4), ReadText(reader, 5),
            reader.GetString(6), reader.GetString(7), reader.GetInt16(8),
            ReadTime(reader, 9), reader.GetFieldValue<DateTimeOffset>(10), ReadText(reader, 11));
        return new AuthAccount(profile, ReadTime(reader, 12));
    }

    internal static string? ReadText(NpgsqlDataReader reader, int column) =>
        reader.IsDBNull(column) ? null : reader.GetString(column);

    internal static DateTimeOffset? ReadTime(NpgsqlDataReader reader, int column) =>
        reader.IsDBNull(column) ? null : reader.GetFieldValue<DateTimeOffset>(column);

    private static Task InsertLockNotificationAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        UserProfileResponse profile, CancellationToken cancellationToken) =>
        NotificationService.WriteAsync(connection, transaction, profile.Id, "ACCOUNT_LOCKED", null, profile.PreferredLocale,
            new() { ["attempts"] = MaxFailedAttempts.ToString(), ["minutes"] = LockMinutes.ToString() }, cancellationToken);
}
