using System.Globalization;
using Npgsql;

namespace LibSeat.Api;

public sealed record ReservationSlot(Guid SeatId, DateOnly Date, TimeOnly Start, TimeOnly End);

public sealed class ReservationCreator(NpgsqlDataSource dataSource, TimeProvider clock)
{
    private static readonly TimeZoneInfo BusinessZone = TimeZoneInfo.FindSystemTimeZoneById("Asia/Shanghai");

    private sealed record Account(string Status, DateTimeOffset? LockedUntil, DateTimeOffset? SuspendedUntil, string? Locale);
    private sealed record Seat(Guid LibraryId, string Number, short Floor, string Area, string Status, string LibraryName);
    private sealed record Rules(TimeOnly Opens, TimeOnly Closes, short AdvanceDays, short MinimumMinutes,
        short MaximumHours, short DailyHours, short CheckinEarlyMinutes, short CheckinLateMinutes);

    public async Task<ApiResult<ReservationResponse>> CreateAsync(
        Guid userId, ReservationSlot slot, bool english, CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        // A fresh statement snapshot after each lock sees bookings committed while waiting for the lock.
        await using var transaction = await connection.BeginTransactionAsync(System.Data.IsolationLevel.ReadCommitted, cancellationToken);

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

        var now = clock.GetUtcNow();
        if (AuthAccount.LoginError(user.Status, user.LockedUntil, now) is { } accountError)
        {
            return ApiResult<ReservationResponse>.AuthFailure(accountError, english);
        }

        if (user.Status == "SUSPENDED" || user.SuspendedUntil > now)
        {
            return ApiResult<ReservationResponse>.AuthFailure("A0602", english);
        }

        if (seat.Status != "AVAILABLE")
        {
            return Failure("B0100", "座位不可用", "Seat unavailable", english);
        }

        if (slot.Start >= slot.End)
        {
            return Failure("A0402", "开始时间必须早于结束时间", "Start time must be before end time.", english);
        }

        if (slot.Start.Ticks % TimeSpan.TicksPerMinute != 0 || slot.End.Ticks % TimeSpan.TicksPerMinute != 0)
        {
            return Failure("A0402", "时段必须为整分钟且开始早于结束", "Use whole minutes and choose a start time before the end.", english);
        }

        var localNow = TimeZoneInfo.ConvertTime(now, BusinessZone).DateTime;
        var startsAt = slot.Date.ToDateTime(slot.Start);
        var endsAt = slot.Date.ToDateTime(slot.End);
        if (startsAt < localNow)
        {
            return Failure("A0400", "不能预约过去的时间", "You cannot reserve a time in the past.", english);
        }

        var rules = await LoadRulesAsync(connection, transaction, seat.LibraryId, cancellationToken);
        if (rules is null)
        {
            return Failure("C0001", "系统规则未配置", "Reservation rules are not configured.", english);
        }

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

        var (usedSeconds, conflict) = await ReadUsageAsync(connection, transaction, userId, slot, cancellationToken);
        if (usedSeconds + duration.TotalSeconds > rules.DailyHours * 3600L)
        {
            return Failure("B0210", "超出每日累计预约时长上限", "Your daily reservation limit would be exceeded", english);
        }

        if (conflict)
        {
            return Failure("B0200", "预约时段冲突", "This reservation overlaps an existing booking", english);
        }

        var (reservationId, createdAt) = await InsertReservationAsync(connection, transaction, userId, slot, cancellationToken);
        await InsertNotificationAsync(connection, transaction, userId, reservationId, slot, seat, user.Locale, cancellationToken);
        await ConvertMatchingWaitlistsAsync(connection, transaction, userId, reservationId, slot, cancellationToken);

        var projectedAt = TimeZoneInfo.ConvertTime(clock.GetUtcNow(), BusinessZone).DateTime;
        var response = new ReservationResponse(reservationId, slot.SeatId, seat.Number, seat.LibraryName, seat.Floor, seat.Area,
            slot.Date, slot.Start, slot.End, "ACTIVE", null, null, null, createdAt, null, null,
            projectedAt <= startsAt.AddMinutes(-30),
            projectedAt >= startsAt.AddMinutes(-rules.CheckinEarlyMinutes) &&
            projectedAt <= startsAt.AddMinutes(rules.CheckinLateMinutes) && projectedAt < endsAt,
            false, false, null);
        await transaction.CommitAsync(cancellationToken);
        return ApiResult<ReservationResponse>.Success(response);
    }

    private static async Task<Account?> LockAccountAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid userId, CancellationToken cancellationToken)
    {
        await using var command = Command(connection, transaction, """
            SELECT status::text, locked_until, suspended_until, preferred_locale FROM users WHERE user_id = $1 FOR UPDATE
            """, userId);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        return await reader.ReadAsync(cancellationToken)
            ? new Account(reader.GetString(0), reader.IsDBNull(1) ? null : reader.GetFieldValue<DateTimeOffset>(1),
                reader.IsDBNull(2) ? null : reader.GetFieldValue<DateTimeOffset>(2), reader.IsDBNull(3) ? null : reader.GetString(3))
            : null;
    }

    private static async Task<Seat?> LockSeatAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid seatId, CancellationToken cancellationToken)
    {
        await using var command = Command(connection, transaction, """
            SELECT s.library_id, s.seat_no, s.floor, s.area::text, s.status::text, l.name
            FROM seats s JOIN libraries l ON l.library_id = s.library_id WHERE s.seat_id = $1 FOR UPDATE OF s
            """, seatId);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        return await reader.ReadAsync(cancellationToken)
            ? new Seat(reader.GetGuid(0), reader.GetString(1), reader.GetInt16(2), reader.GetString(3), reader.GetString(4), reader.GetString(5))
            : null;
    }

    private static async Task<Rules?> LoadRulesAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid libraryId, CancellationToken cancellationToken)
    {
        await using var command = Command(connection, transaction, """
            SELECT open_time_start, open_time_end, advance_days_max, single_min_minutes,
                   single_max_hours, daily_max_hours, checkin_early_minutes, checkin_late_minutes
            FROM system_rules WHERE library_id = $1 OR library_id IS NULL
            ORDER BY library_id NULLS LAST LIMIT 1
            """, libraryId);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        return await reader.ReadAsync(cancellationToken)
            ? new Rules(reader.GetFieldValue<TimeOnly>(0), reader.GetFieldValue<TimeOnly>(1), reader.GetInt16(2),
                reader.GetInt16(3), reader.GetInt16(4), reader.GetInt16(5), reader.GetInt16(6), reader.GetInt16(7))
            : null;
    }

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

    private static async Task InsertNotificationAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid userId, Guid reservationId, ReservationSlot slot, Seat seat, string? locale, CancellationToken cancellationToken)
    {
        var date = slot.Date.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var start = slot.Start.ToString("HH:mm", CultureInfo.InvariantCulture);
        var end = slot.End.ToString("HH:mm", CultureInfo.InvariantCulture);
        var english = locale == "en-US";
        var title = english ? "Reservation confirmed" : "预约成功";
        var content = english
            ? $"Your reservation at {seat.LibraryName} on {date}, {start}–{end} for seat {seat.Number} is confirmed."
            : $"您已成功预约 {seat.LibraryName} {date} {start}–{end} 的座位 {seat.Number}。";

        await using var command = Command(connection, transaction, """
            INSERT INTO notifications (user_id, type, title, content, related_id, template_id, template_args)
            VALUES ($1, 'RESERVATION_SUCCESS', $2, $3, $4, 'RESERVATION_SUCCESS:v1',
                jsonb_build_object('library', $5, 'date', $6, 'start', $7, 'end', $8, 'seat', $9))
            """, userId, title, content, reservationId, seat.LibraryName, date, start, end, seat.Number);
        await command.ExecuteNonQueryAsync(cancellationToken);
    }

    private async Task ConvertMatchingWaitlistsAsync(NpgsqlConnection connection, NpgsqlTransaction transaction,
        Guid userId, Guid reservationId, ReservationSlot slot, CancellationToken cancellationToken)
    {
        await using var command = Command(connection, transaction, """
            WITH candidates AS (
                SELECT waitlist_id, status FROM waitlists WHERE user_id = $1 AND seat_id = $2 AND date = $3
                AND status IN ('WAITING', 'NOTIFIED') AND start_time <= $4 AND end_time >= $5
            ), converted AS (
                UPDATE waitlists w SET status = 'CONVERTED' FROM candidates c WHERE w.waitlist_id = c.waitlist_id
                RETURNING w.waitlist_id, c.status::text AS previous_status, w.offered_start_time, w.offered_end_time,
                    CASE WHEN w.notified_at IS NOT NULL THEN w.expires_at END AS notification_deadline
            )
            INSERT INTO waitlist_events (waitlist_id, occurred_at, from_status, to_status, event_type,
                terminal_reason, offered_start_time, offered_end_time, notification_deadline, reservation_id, conversion_source)
            SELECT waitlist_id, $6, previous_status, 'CONVERTED', 'TERMINATED', 'CONVERTED',
                offered_start_time, offered_end_time, notification_deadline, $7, 'RESERVATION_MATCH' FROM converted
            """, userId, slot.SeatId, slot.Date, slot.Start, slot.End, clock.GetUtcNow(), reservationId);
        await command.ExecuteNonQueryAsync(cancellationToken);
    }

    private static NpgsqlCommand Command(NpgsqlConnection connection, NpgsqlTransaction transaction, string sql, params object[] values)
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
