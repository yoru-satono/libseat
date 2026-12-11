using System.Globalization;
using Npgsql;

namespace LibSeat.Api;

public sealed record ReservationSlot(Guid SeatId, DateOnly Date, TimeOnly Start, TimeOnly End);

public sealed partial class ReservationService(NpgsqlDataSource dataSource, TimeProvider clock)
{
    private static readonly TimeZoneInfo BusinessZone = TimeZoneInfo.FindSystemTimeZoneById("Asia/Shanghai");

    private sealed record Account(string Status, DateTimeOffset? LockedUntil, DateTimeOffset? SuspendedUntil, string? Locale, short NoShowCount);
    private sealed record Seat(Guid LibraryId, string Number, short Floor, string Area, string Status, string LibraryName, string? QrToken);
    private sealed record Rules(TimeOnly Opens, TimeOnly Closes, short AdvanceDays, short MinimumMinutes,
        short MaximumHours, short DailyHours, short CheckinEarlyMinutes, short CheckinLateMinutes, short NoShowThreshold, short SuspendDays);

    public async Task<ApiResult<ReservationResponse>> CreateAsync(
        Guid userId, ReservationSlot slot, bool english, CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        // A fresh statement snapshot after each lock sees bookings committed while waiting for the lock.
        await using var transaction = await connection.BeginTransactionAsync(System.Data.IsolationLevel.ReadCommitted, cancellationToken);

        var result = await CreateAsync(transaction, userId, slot, english, cancellationToken);
        if (result.Code == "00000") await transaction.CommitAsync(cancellationToken);
        return result;
    }

    internal async Task<ApiResult<ReservationResponse>> CreateAsync(NpgsqlTransaction transaction, Guid userId,
        ReservationSlot slot, bool english, CancellationToken cancellationToken, bool preview = false)
    {
        var connection = transaction.Connection!;
        var user = await LockAccountAsync(connection, transaction, userId, cancellationToken);
        if (user is null)
        {
            return Failure("A0410", "资源不存在", "Resource not found", english);
        }

        var seat = await LockSeatAsync(connection, transaction, slot.SeatId, cancellationToken);
        if (seat is null)
        {
            return Failure("A0410", "座位不存在", "Seat not found", english);
        }

        return await CreateLockedAsync(connection, transaction, userId, user, seat, slot, english, null, cancellationToken, preview);
    }

    private async Task<ApiResult<ReservationResponse>> CreateLockedAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid userId, Account user, Seat seat, ReservationSlot slot, bool english, Guid? confirmedWaitlist, CancellationToken cancellationToken,
        bool preview = false)
    {
        var now = clock.GetUtcNow();
        if (AllocationError(user, now) is { } accountError)
        {
            return ApiResult<ReservationResponse>.AuthFailure(accountError, english);
        }

        if (seat.Status != "AVAILABLE")
        {
            return Failure("B0100", "座位不可用", "Seat unavailable", english);
        }

        var localNow = LocalTimeAt(now);
        if (ValidateSlotTime(slot, localNow, english) is { } timeError)
        {
            return timeError;
        }

        var rules = await LoadRulesAsync(connection, transaction, seat.LibraryId, cancellationToken);
        if (rules is null)
        {
            return MissingRules(english);
        }

        if (ValidateSlotRules(slot, rules, localNow, english) is { } ruleError)
        {
            return ruleError;
        }

        var (usedSeconds, conflict) = await ReadUsageAsync(connection, transaction, userId, slot, cancellationToken);
        if (OverDailyLimit(slot, rules, usedSeconds))
        {
            return DailyLimit(english);
        }

        if (conflict)
        {
            return Failure("B0200", "预约时段冲突", "This reservation overlaps an existing booking", english);
        }

        if (preview) return ApiResult<ReservationResponse>.Success(null);
        var (reservationId, createdAt) = await InsertReservationAsync(connection, transaction, userId, slot, cancellationToken);
        await InsertNotificationAsync(connection, transaction, userId, reservationId, slot, seat, user.Locale, cancellationToken);
        await ConvertMatchingWaitlistsAsync(connection, transaction, userId, reservationId, slot, confirmedWaitlist, cancellationToken);

        var booking = new Booking(reservationId, userId, slot, "ACTIVE", null, null, null, null, createdAt, null, null);
        var response = Project(booking, seat, rules, true, false, false, LocalTimeAt(clock.GetUtcNow()), english);
        return ApiResult<ReservationResponse>.Success(response);
    }

    private static string? AllocationError(Account user, DateTimeOffset now) =>
        AuthAccount.LoginError(user.Status, user.LockedUntil, now) ??
        (user.Status == "SUSPENDED" || user.SuspendedUntil > now ? "A0602" : null);

    private static DateTime LocalTimeAt(DateTimeOffset at) => TimeZoneInfo.ConvertTime(at, BusinessZone).DateTime;

    internal static DateTimeOffset AtBusinessTime(DateTime local) => new(local, BusinessZone.GetUtcOffset(local));

    private static ApiResult<ReservationResponse> MissingRules(bool english) =>
        Failure("C0001", "系统规则未配置", "Reservation rules are not configured.", english);

    private static ApiResult<ReservationResponse> DailyLimit(bool english) =>
        Failure("B0210", "超出每日累计预约时长上限", "Your daily reservation limit would be exceeded", english);

    private static bool OverDailyLimit(ReservationSlot slot, Rules rules, long usedSeconds) =>
        usedSeconds + (slot.End - slot.Start).TotalSeconds > rules.DailyHours * 3600L;

    private static ApiResult<ReservationResponse>? ValidateSlotTime(ReservationSlot slot, DateTime localNow, bool english,
        bool separateOrderError = true)
    {
        if (separateOrderError && slot.Start >= slot.End)
        {
            return Failure("A0402", "开始时间必须早于结束时间", "Start time must be before end time.", english);
        }

        if (slot.Start >= slot.End || slot.Start.Ticks % TimeSpan.TicksPerMinute != 0 || slot.End.Ticks % TimeSpan.TicksPerMinute != 0)
        {
            return Failure("A0402", "时段必须为整分钟且开始早于结束", "Use whole minutes and choose a start time before the end.", english);
        }

        return slot.Date.ToDateTime(slot.Start) < localNow
            ? Failure("A0400", "不能预约过去的时间", "You cannot reserve a time in the past.", english) : null;
    }

    private static ApiResult<ReservationResponse>? ValidateSlotRules(ReservationSlot slot, Rules rules, DateTime localNow, bool english)
    {
        var today = DateOnly.FromDateTime(localNow);
        if (slot.Date.DayNumber - today.DayNumber > rules.AdvanceDays)
        {
            return Failure("B0201", "超出最大提前预约天数", "The reservation is too far in advance", english);
        }

        if (slot.Start < rules.Opens || slot.End > rules.Closes)
        {
            return Failure("B0203", "预约时间超出图书馆开放时间", "The reservation falls outside library opening hours", english);
        }

        var duration = slot.End - slot.Start;
        if (duration.TotalMinutes < rules.MinimumMinutes)
        {
            return Failure("B0202", $"预约时长不得少于 {rules.MinimumMinutes} 分钟",
                $"A reservation must be at least {rules.MinimumMinutes} minutes long.", english) with
            {
                Reason = "RESERVATION_TOO_SHORT", Details = new Dictionary<string, object> { ["minMinutes"] = rules.MinimumMinutes }
            };
        }

        if (duration.TotalHours > rules.MaximumHours)
        {
            return Failure("B0202", $"单次预约时长不得超过 {rules.MaximumHours} 小时",
                $"A reservation cannot exceed {rules.MaximumHours} hours.", english) with
            {
                Reason = "RESERVATION_TOO_LONG", Details = new Dictionary<string, object> { ["maxMinutes"] = rules.MaximumHours * 60 }
            };
        }

        return null;
    }

    private static async Task<Account?> LockAccountAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid userId, CancellationToken cancellationToken)
    {
        await using var command = Command(connection, transaction, """
            SELECT status::text, locked_until, suspended_until, preferred_locale, no_show_count FROM users WHERE user_id = $1 FOR UPDATE
            """, userId);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        return await reader.ReadAsync(cancellationToken)
            ? new Account(reader.GetString(0), reader.IsDBNull(1) ? null : reader.GetFieldValue<DateTimeOffset>(1),
                reader.IsDBNull(2) ? null : reader.GetFieldValue<DateTimeOffset>(2), reader.IsDBNull(3) ? null : reader.GetString(3), reader.GetInt16(4))
            : null;
    }

    private static async Task<Seat?> LockSeatAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid seatId, CancellationToken cancellationToken)
    {
        await using var command = Command(connection, transaction, """
            SELECT s.library_id, s.seat_no, s.floor, s.area::text, s.status::text, l.name, s.qr_token
            FROM seats s JOIN libraries l ON l.library_id = s.library_id WHERE s.seat_id = $1 FOR UPDATE OF s
            """, seatId);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        return await reader.ReadAsync(cancellationToken)
            ? new Seat(reader.GetGuid(0), reader.GetString(1), reader.GetInt16(2), reader.GetString(3), reader.GetString(4), reader.GetString(5),
                reader.IsDBNull(6) ? null : reader.GetString(6))
            : null;
    }

    private static async Task<Rules?> LoadRulesAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid libraryId, CancellationToken cancellationToken)
    {
        await using var command = Command(connection, transaction, """
            SELECT open_time_start, open_time_end, advance_days_max, single_min_minutes,
                   single_max_hours, daily_max_hours, checkin_early_minutes, checkin_late_minutes, no_show_threshold, suspend_days
            FROM system_rules WHERE library_id = $1 OR library_id IS NULL
            ORDER BY library_id NULLS LAST LIMIT 1
            """, libraryId);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        return await reader.ReadAsync(cancellationToken) ? ReadRules(reader, 0) : null;
    }

    private static Rules ReadRules(NpgsqlDataReader reader, int offset) =>
        new(reader.GetFieldValue<TimeOnly>(offset), reader.GetFieldValue<TimeOnly>(offset + 1), reader.GetInt16(offset + 2),
            reader.GetInt16(offset + 3), reader.GetInt16(offset + 4), reader.GetInt16(offset + 5),
            reader.GetInt16(offset + 6), reader.GetInt16(offset + 7), reader.GetInt16(offset + 8), reader.GetInt16(offset + 9));

    private static async Task<(long UsedSeconds, bool Conflict)> ReadUsageAsync(NpgsqlConnection connection,
        NpgsqlTransaction transaction, Guid userId, ReservationSlot slot, CancellationToken cancellationToken)
    {
        await using var command = Command(connection, transaction, """
            SELECT COALESCE((
                SELECT sum(GREATEST(0, trunc(EXTRACT(EPOCH FROM (
                    CASE WHEN status = 'COMPLETED'
                         THEN LEAST(date + end_time, completed_at AT TIME ZONE 'Asia/Shanghai')
                         ELSE date + end_time END - (date + start_time)
                )))))
                FROM reservations WHERE user_id = $1 AND date = $2 AND status NOT IN ('CANCELLED', 'NO_SHOW')
            ), 0)::bigint, EXISTS (
                SELECT 1 FROM reservations WHERE seat_id = $3 AND date = $2
                AND start_time < $5 AND end_time > $4 AND status IN ('ACTIVE', 'CHECKED_IN', 'IN_USE')
            )
            """, userId, slot.Date, slot.SeatId, slot.Start, slot.End);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        await reader.ReadAsync(cancellationToken);
        return (reader.GetInt64(0), reader.GetBoolean(1));
    }

    private static async Task<(Guid Id, DateTimeOffset CreatedAt)> InsertReservationAsync(NpgsqlConnection connection,
        NpgsqlTransaction transaction, Guid userId, ReservationSlot slot, CancellationToken cancellationToken)
    {
        await using var insert = Command(connection, transaction, """
            INSERT INTO reservations (user_id, seat_id, date, start_time, end_time)
            VALUES ($1, $2, $3, $4, $5) RETURNING reservation_id, created_at
            """, userId, slot.SeatId, slot.Date, slot.Start, slot.End);
        await using var reader = await insert.ExecuteReaderAsync(cancellationToken);
        await reader.ReadAsync(cancellationToken);
        return (reader.GetGuid(0), reader.GetFieldValue<DateTimeOffset>(1));
    }

    private static Task InsertNotificationAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid userId, Guid reservationId, ReservationSlot slot, Seat seat, string? locale, CancellationToken cancellationToken)
    {
        var date = slot.Date.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var start = slot.Start.ToString("HH:mm", CultureInfo.InvariantCulture);
        var end = slot.End.ToString("HH:mm", CultureInfo.InvariantCulture);
        return NotificationService.WriteAsync(connection, transaction, userId, "RESERVATION_SUCCESS", reservationId, locale,
            new() { ["library"] = seat.LibraryName, ["date"] = date, ["start"] = start, ["end"] = end, ["seat"] = seat.Number },
            cancellationToken);
    }

    private async Task ConvertMatchingWaitlistsAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid userId, Guid reservationId, ReservationSlot slot, Guid? confirmedWaitlist, CancellationToken cancellationToken)
    {
        await using var command = Command(connection, transaction, """
            WITH candidates AS (
                SELECT waitlist_id, status FROM waitlists WHERE user_id = $1 AND seat_id = $2 AND date = $3
                AND status IN ('WAITING', 'NOTIFIED') AND (waitlist_id = $8 OR (start_time <= $4 AND end_time >= $5))
            ), converted AS (
                UPDATE waitlists w SET status = 'CONVERTED' FROM candidates c WHERE w.waitlist_id = c.waitlist_id
                RETURNING w.waitlist_id, c.status::text AS previous_status, w.offered_start_time, w.offered_end_time,
                    CASE WHEN w.notified_at IS NOT NULL THEN w.expires_at END AS notification_deadline
            )
            INSERT INTO waitlist_events (waitlist_id, occurred_at, from_status, to_status, event_type,
                terminal_reason, offered_start_time, offered_end_time, notification_deadline, reservation_id, conversion_source)
            SELECT waitlist_id, $6, previous_status, 'CONVERTED', 'TERMINATED', 'CONVERTED',
                offered_start_time, offered_end_time, notification_deadline, $7,
                CASE WHEN waitlist_id = $8 THEN 'WAITLIST_CONFIRM' ELSE 'RESERVATION_MATCH' END FROM converted
            """, userId, slot.SeatId, slot.Date, slot.Start, slot.End, clock.GetUtcNow(), reservationId);
        AddNullable(command, NpgsqlTypes.NpgsqlDbType.Uuid, confirmedWaitlist);
        await command.ExecuteNonQueryAsync(cancellationToken);
    }

    private static NpgsqlCommand Command(NpgsqlConnection connection, NpgsqlTransaction? transaction, string sql, params object[] values)
    {
        var command = new NpgsqlCommand(sql, connection, transaction);
        foreach (var value in values)
        {
            command.Parameters.Add(new NpgsqlParameter { Value = value });
        }

        return command;
    }

    private static ApiResult<ReservationResponse> Failure(string code, string chinese, string english, bool preferEnglish) =>
        ApiResult<ReservationResponse>.Failure(code, preferEnglish ? english : chinese);
}
