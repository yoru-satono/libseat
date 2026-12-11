using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed partial class ReservationService
{
    private const string BookingColumns = """
        r.reservation_id, r.user_id, r.seat_id, r.date, r.start_time, r.end_time, r.status::text,
        r.parent_id, r.checkin_at, r.cancelled_at, r.cancel_reason, r.created_at, r.completed_at, r.cancel_reason_type
        """;

    internal const int CancelBeforeMinutes = 30;
    internal const int RenewBeforeMinutes = 15;

    private const string OccupyingStates = "'ACTIVE', 'CHECKED_IN', 'IN_USE'";

    private const string BookingConditions = """
        (@owner IS NULL OR user_id = @owner)
        AND (@id IS NULL OR reservation_id = @id)
        AND (@status IS NULL OR status = CAST(@status AS reservation_status))
        AND (@from_date IS NULL OR date >= @from_date) AND (@to_date IS NULL OR date <= @to_date)
        """;

    private sealed record Booking(Guid Id, Guid UserId, ReservationSlot Slot, string Status, Guid? ParentId,
        DateTimeOffset? CheckinAt, DateTimeOffset? CancelledAt, string? CancelReason, DateTimeOffset CreatedAt,
        DateTimeOffset? CompletedAt, string? CancelReasonType)
    {
        public DateTime StartsAt => Slot.Date.ToDateTime(Slot.Start);
        public DateTime EndsAt => Slot.Date.ToDateTime(Slot.End);
    }

    private sealed record BookingFilter(Guid OwnerId, Guid? ReservationId = null,
        string? Status = null, DateOnly? From = null, DateOnly? To = null, int Page = 1, int PageSize = 20);

    public async Task<ApiResult<PageResult<ReservationResponse>>> ListAsync(Guid userId, string? status, DateOnly? from,
        DateOnly? to, int page, int pageSize, bool english, CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        return await ReadViewsAsync(connection, null, new(userId, Status: status, From: from, To: to, Page: page, PageSize: pageSize),
            english, cancellationToken);
    }

    public async Task<ApiResult<ReservationResponse>> GetAsync(Guid userId, Guid id, bool english, CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        var booking = await ReadBookingAsync(connection, null, id, forUpdate: false, cancellationToken);
        if (booking is null)
        {
            return NotFound(english);
        }

        return booking.UserId == userId
            ? await ReadViewAsync(connection, null, userId, id, english, cancellationToken)
            : ApiResult<ReservationResponse>.AuthFailure("A0301", english);
    }

    private async Task<ApiResult<ReservationResponse>> ReadViewAsync(NpgsqlConnection connection, NpgsqlTransaction? transaction,
        Guid userId, Guid id, bool english, CancellationToken cancellationToken)
    {
        var page = await ReadViewsAsync(connection, transaction, new(userId, id), english, cancellationToken);
        return page.Data is { } data
            ? (data.Items.Count == 0 ? NotFound(english) : ApiResult<ReservationResponse>.Success(data.Items[0]))
            : ApiResult<ReservationResponse>.Failure(page.Code, page.Message);
    }

    private async Task<ApiResult<PageResult<ReservationResponse>>> ReadViewsAsync(NpgsqlConnection connection, NpgsqlTransaction? transaction,
        BookingFilter filter, bool english, CancellationToken cancellationToken)
    {
        var now = clock.GetUtcNow();
        var localNow = BusinessTime.ToLocal(now).DateTime;
        await using var command = Command(connection, transaction, $"""
            WITH matching AS (
                SELECT * FROM reservations WHERE {BookingConditions}
            )
            SELECT {BookingColumns}, s.library_id, s.seat_no, s.floor, s.area::text, s.status::text, l.name,
                u.status::text, u.locked_until, u.suspended_until,
                rules.open_time_start, rules.open_time_end, rules.advance_days_max, rules.single_min_minutes,
                rules.single_max_hours, rules.daily_max_hours, rules.checkin_early_minutes, rules.checkin_late_minutes,
                rules.no_show_threshold, rules.suspend_days,
                children.occupied, children.started, totals.total
            FROM (SELECT count(*) AS total FROM matching) totals
            LEFT JOIN (
                SELECT * FROM matching ORDER BY created_at DESC, reservation_id LIMIT @limit OFFSET @offset
            ) r ON TRUE
            LEFT JOIN seats s ON s.seat_id = r.seat_id
            LEFT JOIN libraries l ON l.library_id = s.library_id
            LEFT JOIN users u ON u.user_id = r.user_id
            LEFT JOIN LATERAL (
                SELECT * FROM system_rules WHERE library_id = s.library_id OR library_id IS NULL
                ORDER BY library_id NULLS LAST LIMIT 1
            ) rules ON r.reservation_id IS NOT NULL
            LEFT JOIN LATERAL (
                SELECT count(*) <> 0 AS occupied,
                       count(*) FILTER (WHERE c.date + c.start_time <= @local_now) <> 0 AS started
                FROM reservations c WHERE c.parent_id = r.reservation_id AND c.status IN ({OccupyingStates})
            ) children ON r.reservation_id IS NOT NULL
            ORDER BY r.created_at DESC, r.reservation_id
            """);

        BindBookingFilter(command, filter.OwnerId, filter.ReservationId, filter.Status, filter.From, filter.To);
        command.Bind("limit", NpgsqlDbType.Integer, filter.PageSize);
        command.Bind("offset", NpgsqlDbType.Bigint, (long)(filter.Page - 1) * filter.PageSize);
        command.Bind("local_now", NpgsqlDbType.Timestamp, localNow);

        var items = new List<ReservationResponse>();
        long total = 0;
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        while (await reader.ReadAsync(cancellationToken))
        {
            total = reader.GetInt64(35);
            if (reader.IsDBNull(0))
            {
                continue;
            }

            if (reader.IsDBNull(23))
            {
                var error = MissingRules(english);
                return ApiResult<PageResult<ReservationResponse>>.Failure(error.Code, error.Message);
            }

            var seat = new Seat(reader.GetGuid(14), reader.GetString(15), reader.GetInt16(16), reader.GetString(17),
                reader.GetString(18), reader.GetString(19), null);
            var user = new Account(reader.GetString(20), ReadTime(reader, 21), ReadTime(reader, 22), null, 0);
            items.Add(Project(ReadBooking(reader), seat, ReadRules(reader, 23), AllocationError(user, now) is null,
                reader.GetBoolean(33), reader.GetBoolean(34), localNow, english));
        }

        return ApiResult<PageResult<ReservationResponse>>.Success(
            new(items, total, filter.Page, filter.PageSize, (total + filter.PageSize - 1) / filter.PageSize));
    }

    private static async Task<Booking?> ReadBookingAsync(NpgsqlConnection connection, NpgsqlTransaction? transaction,
        Guid id, bool forUpdate, CancellationToken cancellationToken)
    {
        var lockClause = forUpdate ? " FOR UPDATE" : "";
        await using var command = Command(connection, transaction,
            $"SELECT {BookingColumns} FROM reservations r WHERE r.reservation_id = $1{lockClause}", id);
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        return await reader.ReadAsync(cancellationToken) ? ReadBooking(reader) : null;
    }

    private static Booking ReadBooking(NpgsqlDataReader reader) => new(
        reader.GetGuid(0), reader.GetGuid(1), new ReservationSlot(reader.GetGuid(2), reader.GetFieldValue<DateOnly>(3),
            reader.GetFieldValue<TimeOnly>(4), reader.GetFieldValue<TimeOnly>(5)), reader.GetString(6),
        reader.IsDBNull(7) ? null : reader.GetGuid(7), ReadTime(reader, 8), ReadTime(reader, 9),
        reader.IsDBNull(10) ? null : reader.GetString(10), reader.GetFieldValue<DateTimeOffset>(11), ReadTime(reader, 12),
        reader.IsDBNull(13) ? null : reader.GetString(13));

    private static DateTimeOffset? ReadTime(NpgsqlDataReader reader, int column) =>
        reader.IsDBNull(column) ? null : reader.GetFieldValue<DateTimeOffset>(column);

    private static ReservationResponse Project(Booking booking, Seat seat, Rules rules, bool eligible,
        bool occupiedChild, bool activeChild, DateTime localNow, bool english) => new(
        booking.Id, booking.Slot.SeatId, seat.Number, seat.LibraryName, seat.Floor, seat.Area, booking.Slot.Date,
        booking.Slot.Start, booking.Slot.End, booking.Status, booking.CheckinAt, booking.CancelledAt,
        CancelReason(booking, english),
        booking.CreatedAt, booking.CompletedAt, booking.ParentId, CanCancel(booking, localNow), CanCheckin(booking, rules, localNow),
        CanRenew(booking, seat, eligible, occupiedChild, localNow), CanCheckout(booking, activeChild, localNow), booking.CancelReasonType);

    private static bool IsCheckedIn(Booking booking) => booking.Status is "CHECKED_IN" or "IN_USE";

    private static bool CanCancel(Booking booking, DateTime localNow) =>
        booking.Status == "ACTIVE" && localNow <= booking.StartsAt.AddMinutes(-CancelBeforeMinutes);

    private static bool CanCheckin(Booking booking, Rules rules, DateTime localNow) =>
        booking.Status == "ACTIVE" && localNow >= booking.StartsAt.AddMinutes(-rules.CheckinEarlyMinutes) &&
        localNow <= booking.StartsAt.AddMinutes(rules.CheckinLateMinutes) && localNow < booking.EndsAt;

    private static bool CanRenew(Booking booking, Seat seat, bool eligible, bool occupiedChild, DateTime localNow) =>
        IsCheckedIn(booking) && seat.Status == "AVAILABLE" && eligible && !occupiedChild &&
        localNow >= booking.EndsAt.AddMinutes(-RenewBeforeMinutes) && localNow < booking.EndsAt;

    private static bool CanCheckout(Booking booking, bool activeChild, DateTime localNow) =>
        IsCheckedIn(booking) && !activeChild && (booking.ParentId is null || localNow >= booking.StartsAt);

    private static string UnusedExtensionReason(bool english) => english
        ? "Unused extension canceled on checkout" : "签退取消未使用续约";

    private static string AdminCancelReason(bool english) => english ? "Canceled by an administrator" : "管理员取消";

    private static string? CancelReason(Booking booking, bool english) => booking.CancelReasonType switch
    {
        "ADMIN" => AdminCancelReason(english),
        "CHECKOUT_UNUSED_RENEWAL" => UnusedExtensionReason(english),
        _ => booking.CancelReason
    };

    private static void BindBookingFilter(NpgsqlCommand command, Guid? owner, Guid? id, string? status, DateOnly? from, DateOnly? to)
    {
        command.Bind("owner", NpgsqlDbType.Uuid, owner);
        command.Bind("id", NpgsqlDbType.Uuid, id);
        command.Bind("status", NpgsqlDbType.Text, status);
        command.Bind("from_date", NpgsqlDbType.Date, from);
        command.Bind("to_date", NpgsqlDbType.Date, to);
    }

    private static ApiResult<ReservationResponse> NotFound(bool english) =>
        Failure("A0410", "预约不存在", "Reservation not found", english);
}
