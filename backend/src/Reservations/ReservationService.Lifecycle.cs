using System.Globalization;
using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed partial class ReservationService
{
    private sealed record Mutation(NpgsqlConnection Connection, NpgsqlTransaction Transaction, Booking Booking,
        Account Account, Seat Seat, DateTimeOffset Now, CancellationToken Token)
    {
        public DateTime LocalNow => BusinessTime.ToLocal(Now).DateTime;
    }

    public Task<ApiResult<ReservationResponse>> CancelAsync(Guid userId, Guid id, string? reason, bool english,
        CancellationToken cancellationToken) => CancelAsync(userId, id, reason, null, english, cancellationToken);

    internal Task<ApiResult<ReservationResponse>> AdminCancelAsync(AdminActor admin, Guid id, bool english, CancellationToken ct) =>
        CancelAsync(null, id, null, admin, english, ct);

    private Task<ApiResult<ReservationResponse>> CancelAsync(Guid? userId, Guid id, string? reason, AdminActor? admin,
        bool english, CancellationToken cancellationToken) => MutateAsync(userId, id, english,
            change => ApplyCancellationAsync(change, reason, admin, english), cancellationToken);

    internal async Task<ApiResult<ReservationResponse>> CancelForActionAsync(NpgsqlTransaction transaction, Guid owner, Guid id,
        bool english, CancellationToken ct)
    {
        var result = await MutateAsync(transaction, owner, id, english, change => ApplyCancellationAsync(change, null, null, english), ct);
        return result.Code == "00000" ? await ReadActionReservationAsync(transaction, owner, id, english, ct) : result;
    }

    internal Task<ApiResult<ReservationResponse>> ReadActionReservationAsync(NpgsqlTransaction transaction, Guid owner, Guid id,
        bool english, CancellationToken ct) => ReadViewAsync(transaction.Connection!, transaction, owner, id, english, ct);

    private async Task<ApiResult<ReservationResponse>> ApplyCancellationAsync(Mutation change, string? reason, AdminActor? admin, bool english)
    {
        var booking = change.Booking;
        if (booking.Status != "ACTIVE")
        {
            return Failure("B0300", "预约已开始，不可取消", "This reservation can no longer be canceled", english);
        }

        if (admin is null && !CanCancel(booking, change.LocalNow))
        {
            return Failure("B0301", "预约开始前30分钟内不可取消", "You cannot cancel less than 30 minutes before the start", english);
        }

        await PersistAsync(change, booking with
        {
            Status = "CANCELLED", CancelledAt = change.Now, CancelReasonType = admin is null ? "USER" : "ADMIN",
            CancelReason = admin is null ? reason ?? booking.CancelReason : AdminCancelReason(english)
        });
        if (admin is null)
        {
            await NotifyChangeAsync(change, "RESERVATION_CANCELLED", booking.Id, booking.Slot.End);
        }
        else
        {
            await NotificationService.WriteAsync(change.Connection, change.Transaction, booking.UserId, "RESERVATION_CANCELLED",
                booking.Id, change.Account.Locale, [], change.Token, "ADMIN_CANCELLED:v1");
        }
        await OfferReleasedSlotAsync(change, booking.Slot.Start, booking.Slot.End);
        if (admin is not null)
            await admin.AuditAsync(change.Transaction, "CANCEL_RESERVATION", "reservation", booking.Id.ToString(), new { cancelledBy = "admin" }, change.Token);
        return ApiResult<ReservationResponse>.Success(null);
    }

    public Task<ApiResult<ReservationResponse>> CheckinAsync(Guid userId, Guid id, string qrToken, bool english,
        CancellationToken cancellationToken) => MutateAsync(userId, id, english, async change =>
    {
        if (change.Booking.Status != "ACTIVE")
        {
            return CheckinClosed(english);
        }

        if (!string.Equals(qrToken, change.Seat.QrToken, StringComparison.Ordinal))
        {
            return Failure("A0400", "二维码无效", "Invalid seat QR code", english);
        }

        var rules = await LoadRulesAsync(change.Connection, change.Transaction, change.Seat.LibraryId, change.Token);
        if (rules is null) return MissingRules(english);
        if (!CanCheckin(change.Booking, rules, change.LocalNow)) return CheckinClosed(english);

        await PersistAsync(change, change.Booking with { Status = "CHECKED_IN", CheckinAt = change.Now });
        return ApiResult<ReservationResponse>.Success(null);
    }, cancellationToken);

    public Task<ApiResult<ReservationResponse>> RenewAsync(Guid userId, Guid id, TimeOnly newEnd, bool english,
        CancellationToken cancellationToken) => MutateAsync(userId, id, english, async change =>
    {
        var booking = change.Booking;
        var children = await ChildStateAsync(change);
        if (!CanRenew(booking, change.Seat, AllocationError(change.Account, change.Now) is null, children.Occupied, change.LocalNow))
        {
            return Failure("B0501", "不在续约时间窗口内", "You are outside the extension window", english);
        }

        if (newEnd <= booking.Slot.End)
        {
            return Failure("A0402", "续约结束时间必须晚于当前结束时间", "Choose an extension end time later than the current end time.", english);
        }

        var slot = booking.Slot with { Start = booking.Slot.End, End = newEnd };
        if (ValidateSlotTime(slot, change.LocalNow, english) is { } timeError) return timeError;
        var rules = await LoadRulesAsync(change.Connection, change.Transaction, change.Seat.LibraryId, change.Token);
        if (rules is null) return MissingRules(english);
        if (ValidateSlotRules(slot, rules, change.LocalNow, english) is { } ruleError) return ruleError;
        var (usedSeconds, conflict) = await ReadUsageAsync(change.Connection, change.Transaction, userId, slot, change.Token);
        if (OverDailyLimit(slot, rules, usedSeconds)) return DailyLimit(english);

        await using var root = Command(change.Connection, change.Transaction, """
            WITH RECURSIVE ancestors AS (
                SELECT reservation_id, parent_id, start_time FROM reservations WHERE reservation_id = $1
                UNION
                SELECT r.reservation_id, r.parent_id, r.start_time FROM reservations r
                JOIN ancestors a ON r.reservation_id = a.parent_id
            ) SELECT start_time FROM ancestors WHERE parent_id IS NULL
            """, id);
        await using (var reader = await root.ExecuteReaderAsync(change.Token))
        {
            if (!await reader.ReadAsync(change.Token)) return NotFound(english);

            var maxMinutes = rules.MaximumHours * 60;
            if ((newEnd - reader.GetFieldValue<TimeOnly>(0)).TotalMinutes > maxMinutes)
            {
                return Failure("B0202", "单次预约时长不合规", "The reservation exceeds the maximum duration.", english) with
                {
                    Reason = "RENEWAL_CHAIN_TOO_LONG", Details = new Dictionary<string, object> { ["maxMinutes"] = maxMinutes }
                };
            }
        }

        if (conflict)
        {
            return Failure("B0500", "该时段已有人预约，无法续约", "This time slot is booked and cannot be extended", english);
        }

        await using var insert = Command(change.Connection, change.Transaction, """
            INSERT INTO reservations (user_id, seat_id, date, start_time, end_time, status, checkin_at, parent_id)
            VALUES ($1, $2, $3, $4, $5, 'CHECKED_IN', $6, $7) RETURNING reservation_id
            """, userId, slot.SeatId, slot.Date, slot.Start, slot.End, change.Now, id);
        var renewedId = (Guid)(await insert.ExecuteScalarAsync(change.Token))!;
        await NotifyChangeAsync(change, "RENEWAL_SUCCESS", renewedId, newEnd);
        return await ReadViewAsync(change.Connection, change.Transaction, userId, renewedId, english, change.Token);
    }, cancellationToken);

    public Task<ApiResult<ReservationResponse>> CheckoutAsync(Guid userId, Guid id, bool english,
        CancellationToken cancellationToken) => MutateAsync(userId, id, english, async change =>
    {
        var booking = change.Booking;
        if (booking.Status == "COMPLETED")
        {
            return await ReadViewAsync(change.Connection, change.Transaction, userId, id, english, change.Token);
        }

        var children = await ChildStateAsync(change);
        if (!CanCheckout(booking, children.Started, change.LocalNow))
        {
            return Failure("B0700", "仅已签到的预约可以签退", "Only checked-in reservations can be checked out", english);
        }

        await PersistAsync(change, booking with { Status = "COMPLETED", CompletedAt = CompletedAt(booking, change.Now) });
        var descendants = new List<Booking>();
        await using var command = Command(change.Connection, change.Transaction, $"""
            WITH RECURSIVE descendants AS (
                SELECT reservation_id FROM reservations WHERE parent_id = $1
                UNION
                SELECT r.reservation_id FROM reservations r JOIN descendants d ON r.parent_id = d.reservation_id
            ) SELECT {BookingColumns} FROM reservations r JOIN descendants d ON r.reservation_id = d.reservation_id
            WHERE r.reservation_id <> $1
            """, id);
        await using (var reader = await command.ExecuteReaderAsync(change.Token))
        {
            while (await reader.ReadAsync(change.Token)) descendants.Add(ReadBooking(reader));
        }

        var releasedEnd = booking.Slot.End;
        foreach (var child in descendants)
        {
            if (child.Slot.End > releasedEnd) releasedEnd = child.Slot.End;
            if (child.Status is not ("ACTIVE" or "CHECKED_IN" or "IN_USE")) continue;

            var updated = child.StartsAt < change.LocalNow
                ? child with { Status = "COMPLETED", CompletedAt = CompletedAt(child, change.Now) }
                : child with
                {
                    Status = "CANCELLED", CancelledAt = change.Now,
                    CancelReasonType = "CHECKOUT_UNUSED_RENEWAL", CancelReason = UnusedExtensionReason(english)
                };
            await PersistAsync(change, updated);
        }

        await OfferReleasedSlotAsync(change, booking.Slot.Start, releasedEnd);
        return await ReadViewAsync(change.Connection, change.Transaction, userId, id, english, change.Token);
    }, cancellationToken);

    private async Task<ApiResult<ReservationResponse>> MutateAsync(Guid? userId, Guid id, bool english,
        Func<Mutation, Task<ApiResult<ReservationResponse>>> action, CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        await using var transaction = await connection.BeginTransactionAsync(System.Data.IsolationLevel.ReadCommitted, cancellationToken);
        var result = await MutateAsync(transaction, userId, id, english, action, cancellationToken);
        if (result.Code == "00000") await transaction.CommitAsync(cancellationToken);
        return result;
    }

    private async Task<ApiResult<ReservationResponse>> MutateAsync(NpgsqlTransaction transaction, Guid? userId, Guid id, bool english,
        Func<Mutation, Task<ApiResult<ReservationResponse>>> action, CancellationToken cancellationToken)
    {
        var connection = transaction.Connection!;
        var snapshot = await ReadBookingAsync(connection, transaction, id, forUpdate: false, cancellationToken);
        if (snapshot is null) return NotFound(english);
        if (userId is { } owner && owner != snapshot.UserId) return ApiResult<ReservationResponse>.AuthFailure("A0301", english);

        var account = await LockAccountAsync(connection, transaction, snapshot.UserId, cancellationToken);
        var seat = await LockSeatAsync(connection, transaction, snapshot.Slot.SeatId, cancellationToken);
        var booking = await ReadBookingAsync(connection, transaction, id, forUpdate: true, cancellationToken);
        if (booking is null || account is null || seat is null) return NotFound(english);

        return await action(new Mutation(connection, transaction, booking, account, seat, clock.GetUtcNow(), cancellationToken));
    }

    private static async Task<(bool Occupied, bool Started)> ChildStateAsync(Mutation change)
    {
        await using var command = Command(change.Connection, change.Transaction, $"""
            SELECT count(*) <> 0, count(*) FILTER (WHERE date + start_time <= $2) <> 0
            FROM reservations WHERE parent_id = $1 AND status IN ({OccupyingStates})
            """, change.Booking.Id, change.LocalNow);
        await using var reader = await command.ExecuteReaderAsync(change.Token);
        await reader.ReadAsync(change.Token);
        return (reader.GetBoolean(0), reader.GetBoolean(1));
    }

    private static async Task PersistAsync(Mutation change, Booking booking)
    {
        await using var command = Command(change.Connection, change.Transaction, """
            UPDATE reservations SET status = CAST($2 AS reservation_status), checkin_at = $3, cancelled_at = $4,
                cancel_reason = $5, completed_at = $6, cancel_reason_type = $7 WHERE reservation_id = $1
            """, booking.Id, booking.Status);
        AddNullable(command, NpgsqlDbType.TimestampTz, booking.CheckinAt?.ToUniversalTime());
        AddNullable(command, NpgsqlDbType.TimestampTz, booking.CancelledAt?.ToUniversalTime());
        AddNullable(command, NpgsqlDbType.Text, booking.CancelReason);
        AddNullable(command, NpgsqlDbType.TimestampTz, booking.CompletedAt?.ToUniversalTime());
        AddNullable(command, NpgsqlDbType.Text, booking.CancelReasonType);
        await command.ExecuteNonQueryAsync(change.Token);
    }

    private static void AddNullable(NpgsqlCommand command, NpgsqlDbType type, object? value) =>
        command.Parameters.Add(new NpgsqlParameter { NpgsqlDbType = type, Value = value ?? DBNull.Value });

    private static DateTimeOffset CompletedAt(Booking booking, DateTimeOffset now) =>
        BusinessTime.ToLocal(now).DateTime < booking.EndsAt ? now : BusinessTime.AtLocal(booking.EndsAt);

    private static ApiResult<ReservationResponse> CheckinClosed(bool english) =>
        Failure("B0400", "不在签到时间窗口内", "You are outside the check-in window", english);

    private static Task NotifyChangeAsync(Mutation change, string type, Guid relatedId, TimeOnly endTime)
    {
        var slot = change.Booking.Slot;
        var date = slot.Date.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var seat = change.Seat;
        var args = new Dictionary<string, string> { ["library"] = seat.LibraryName, ["date"] = date, ["seat"] = seat.Number, ["end"] = LabelTime(endTime) };
        if (type == "RESERVATION_CANCELLED") args["start"] = LabelTime(slot.Start);

        return NotificationService.WriteAsync(change.Connection, change.Transaction, change.Booking.UserId,
            type, relatedId, change.Account.Locale, args, change.Token);
    }

    // Java's LocalTime text omits seconds at the minute boundary and trims fractional zeros.
    private static string LabelTime(TimeOnly time) => time.Ticks % TimeSpan.TicksPerMinute == 0
        ? time.ToString("HH:mm", CultureInfo.InvariantCulture)
        : time.ToString("HH:mm:ss.FFFFFFF", CultureInfo.InvariantCulture);
}
