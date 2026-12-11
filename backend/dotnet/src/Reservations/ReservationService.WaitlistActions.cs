using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed partial class ReservationService
{
    private const string WaitlistColumns = """
        w.waitlist_id, w.user_id, w.seat_id, w.date, w.start_time, w.end_time, w.status::text,
        w.notified_at, w.expires_at, w.created_at, w.offered_start_time, w.offered_end_time
        """;

    private sealed record Waitlist(Guid Id, Guid UserId, ReservationSlot Slot, string Status, DateTimeOffset? NotifiedAt,
        DateTimeOffset ExpiresAt, DateTimeOffset CreatedAt, TimeOnly? OfferedStart, TimeOnly? OfferedEnd)
    {
        public ReservationSlot OfferedSlot => Slot with { Start = OfferedStart ?? Slot.Start, End = OfferedEnd ?? Slot.End };

        public WaitlistResponse Project(string seatNo, string libraryName, short floor, string area) =>
            new(Id, Slot.SeatId, seatNo, libraryName, floor, area, Slot.Date, Slot.Start, Slot.End,
                Status, NotifiedAt, ExpiresAt, CreatedAt, OfferedStart, OfferedEnd);
    }

    public async Task<ApiResult<WaitlistResponse>> JoinWaitlistAsync(Guid userId, ReservationSlot slot, bool english,
        CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        await using var transaction = await connection.BeginTransactionAsync(System.Data.IsolationLevel.ReadCommitted, cancellationToken);
        var account = await LockAccountAsync(connection, transaction, userId, cancellationToken);
        if (account is null) return WaitlistNotFound<WaitlistResponse>(english);
        if (AllocationError(account, clock.GetUtcNow()) is { } initialError)
            return ApiResult<WaitlistResponse>.AuthFailure(initialError, english);

        var seat = await LockSeatAsync(connection, transaction, slot.SeatId, cancellationToken);
        var now = clock.GetUtcNow();
        if (seat is null)
            return ApiResult<WaitlistResponse>.Failure("A0410", english ? "Seat not found" : "座位不存在");
        if (AllocationError(account, now) is { } error) return ApiResult<WaitlistResponse>.AuthFailure(error, english);
        if (seat.Status != "AVAILABLE")
            return ApiResult<WaitlistResponse>.Failure("B0100", english ? "Seat unavailable" : "座位不可用");

        var localNow = BusinessTime.ToLocal(now).DateTime;
        if (ValidateSlotTime(slot, localNow, english, separateOrderError: false) is { } timeError)
            return ApiResult<WaitlistResponse>.Failure(timeError.Code, timeError.Message);
        var rules = await LoadRulesAsync(connection, transaction, seat.LibraryId, cancellationToken);
        if (rules is null) return ApiResult<WaitlistResponse>.Failure("C0001", MissingRules(english).Message);
        if (ValidateSlotRules(slot, rules, localNow, english) is { } ruleError)
        {
            return ApiResult<WaitlistResponse>.Failure(ruleError.Code, ruleError.Message) with
            {
                Reason = ruleError.Reason, Details = ruleError.Details
            };
        }

        await using var duplicate = Command(connection, transaction, """
            SELECT EXISTS (SELECT 1 FROM waitlists WHERE user_id = $1 AND seat_id = $2 AND date = $3
              AND start_time = $4 AND end_time = $5 AND status IN ('WAITING', 'NOTIFIED'))
            """, userId, slot.SeatId, slot.Date, slot.Start, slot.End);
        if ((bool)(await duplicate.ExecuteScalarAsync(cancellationToken))!)
        {
            return ApiResult<WaitlistResponse>.Failure("B0600", english
                ? "You are already on the waitlist for this time slot" : "已在该时段等待队列中");
        }

        var expires = BusinessTime.AtLocal(slot.Date.ToDateTime(slot.End).AddMinutes(-rules.MinimumMinutes)).ToUniversalTime();
        await using var insert = Command(connection, transaction, """
            WITH joined AS (
                INSERT INTO waitlists (user_id, seat_id, date, start_time, end_time, expires_at)
                VALUES ($1, $2, $3, $4, $5, $6) RETURNING waitlist_id, created_at
            ), event AS (
                INSERT INTO waitlist_events (waitlist_id, occurred_at, to_status, event_type)
                SELECT waitlist_id, $7, 'WAITING', 'CREATED' FROM joined
            ) SELECT waitlist_id, created_at FROM joined
            """, userId, slot.SeatId, slot.Date, slot.Start, slot.End, expires, now);
        Waitlist entry;
        await using (var reader = await insert.ExecuteReaderAsync(cancellationToken))
        {
            await reader.ReadAsync(cancellationToken);
            entry = new(reader.GetGuid(0), userId, slot, "WAITING", null, expires,
                reader.GetFieldValue<DateTimeOffset>(1), null, null);
        }

        await transaction.CommitAsync(cancellationToken);
        return ApiResult<WaitlistResponse>.Success(entry.Project(seat.Number, seat.LibraryName, seat.Floor, seat.Area));
    }

    public async Task<ApiResult<PageResult<WaitlistResponse>>> ListWaitlistsAsync(Guid userId, string? status, int page,
        int pageSize, CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        await using var command = Command(connection, null, $"""
            WITH matching AS (
                SELECT * FROM waitlists WHERE user_id = $1 AND ($2 IS NULL OR status = CAST($2 AS waitlist_status))
            ) SELECT {WaitlistColumns}, s.seat_no, l.name, s.floor, s.area::text, totals.total
            FROM (SELECT count(*) AS total FROM matching) totals
            LEFT JOIN (SELECT * FROM matching ORDER BY created_at DESC, waitlist_id LIMIT $3 OFFSET $4) w ON true
            LEFT JOIN seats s ON s.seat_id = w.seat_id LEFT JOIN libraries l ON l.library_id = s.library_id
            ORDER BY w.created_at DESC, w.waitlist_id
            """, userId);
        AddNullable(command, NpgsqlDbType.Text, status);
        command.Parameters.Add(new NpgsqlParameter<int> { TypedValue = pageSize });
        command.Parameters.Add(new NpgsqlParameter<long> { TypedValue = (long)(page - 1) * pageSize });

        var items = new List<WaitlistResponse>();
        long total = 0;
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        while (await reader.ReadAsync(cancellationToken))
        {
            total = reader.GetInt64(16);
            if (!reader.IsDBNull(0))
                items.Add(ReadWaitlist(reader).Project(reader.GetString(12), reader.GetString(13), reader.GetInt16(14), reader.GetString(15)));
        }

        return ApiResult<PageResult<WaitlistResponse>>.Success(new(items, total, page, pageSize, (total + pageSize - 1) / pageSize));
    }

    public Task<ApiResult<object>> CancelWaitlistAsync(Guid userId, Guid id, bool english, CancellationToken cancellationToken) =>
        ChangeOwnedWaitlistAsync<object>(userId, id, english, async (change, row, _) =>
        {
            if (row.Status is not ("WAITING" or "NOTIFIED"))
                return ApiResult<object>.Failure("B0601", english ? "This waitlist entry cannot be canceled" : "等待记录状态不可取消");

            await TerminateWaitlistAsync(change, id, row.Status, "CANCELLED");
            if (row.Status == "NOTIFIED") await OfferReleasedSlotAsync(change);
            return ApiResult<object>.Success(null);
        }, cancellationToken);

    public Task<ApiResult<ReservationResponse>> ConfirmWaitlistAsync(Guid userId, Guid id, bool english,
        CancellationToken cancellationToken) => ChangeOwnedWaitlistAsync<ReservationResponse>(userId, id, english, async (change, row, account) =>
    {
        if (row.Status != "NOTIFIED" || row.ExpiresAt <= change.Now || row.OfferedStart is null || row.OfferedEnd is null)
            return Failure("A0400", "候补通知已失效", "This waitlist offer has expired.", english);

        var start = row.Slot.Date.ToDateTime(row.OfferedStart.Value);
        var earliest = RoundUpMinute(BusinessTime.ToLocal(change.Now).DateTime);
        if (earliest > start) start = earliest;
        var slot = change.Slot with { Start = TimeOnly.FromDateTime(start) };
        return await CreateLockedAsync(change.Connection, change.Transaction, userId, account, change.Seat, slot, english, id, change.Token);
    }, cancellationToken);

    private async Task<ApiResult<T>> ChangeOwnedWaitlistAsync<T>(Guid userId, Guid id, bool english,
        Func<SeatRelease, Waitlist, Account, Task<ApiResult<T>>> action, CancellationToken cancellationToken) where T : class
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        await using var transaction = await connection.BeginTransactionAsync(System.Data.IsolationLevel.ReadCommitted, cancellationToken);
        var snapshot = await FindWaitlistAsync(connection, transaction, id, forUpdate: false, cancellationToken);
        if (snapshot is null) return WaitlistNotFound<T>(english);
        if (snapshot.UserId != userId) return ApiResult<T>.AuthFailure("A0301", english);

        var account = await LockAccountAsync(connection, transaction, userId, cancellationToken);
        var seat = await LockSeatAsync(connection, transaction, snapshot.Slot.SeatId, cancellationToken);
        var row = await FindWaitlistAsync(connection, transaction, id, forUpdate: true, cancellationToken);
        if (row is null || account is null || seat is null) return WaitlistNotFound<T>(english);

        var change = new SeatRelease(connection, transaction, seat, row.OfferedSlot, clock.GetUtcNow(), cancellationToken);
        var result = await action(change, row, account);
        if (result.Code == "00000") await transaction.CommitAsync(cancellationToken);
        return result;
    }

    private static async Task<Waitlist?> FindWaitlistAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid id, bool forUpdate, CancellationToken cancellationToken)
    {
        var lockClause = forUpdate ? " FOR UPDATE" : "";
        await using var command = Command(connection, transaction,
            $"SELECT {WaitlistColumns} FROM waitlists w WHERE waitlist_id = $1{lockClause}", id);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        return await reader.ReadAsync(cancellationToken) ? ReadWaitlist(reader) : null;
    }

    private static Waitlist ReadWaitlist(NpgsqlDataReader reader) => new(reader.GetGuid(0), reader.GetGuid(1),
        new ReservationSlot(reader.GetGuid(2), reader.GetFieldValue<DateOnly>(3), reader.GetFieldValue<TimeOnly>(4), reader.GetFieldValue<TimeOnly>(5)),
        reader.GetString(6), ReadTime(reader, 7), reader.GetFieldValue<DateTimeOffset>(8), reader.GetFieldValue<DateTimeOffset>(9),
        reader.IsDBNull(10) ? null : reader.GetFieldValue<TimeOnly>(10), reader.IsDBNull(11) ? null : reader.GetFieldValue<TimeOnly>(11));

    private static ApiResult<T> WaitlistNotFound<T>(bool english) where T : class =>
        ApiResult<T>.Failure("A0410", english ? "Resource not found" : "资源不存在");
}
