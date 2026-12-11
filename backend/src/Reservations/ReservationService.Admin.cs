using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed record AdminReservationResponse(Guid Id, Guid UserId, string UserNo, string RealName,
    Guid SeatId, string SeatNo, string LibraryName, short Floor, DateOnly Date, TimeOnly StartTime, TimeOnly EndTime,
    string Area, string Status, DateTimeOffset? CheckinAt, DateTimeOffset? CancelledAt, DateTimeOffset CreatedAt,
    string? CancelReason, DateTimeOffset? CompletedAt, Guid? ParentId, string? CancelReasonType);

public sealed partial class ReservationService
{
    private const int ExportLimit = 5000;
    private const string AdminBookingColumns = BookingColumns + ", u.user_no, u.real_name, s.seat_no, l.name, s.floor, s.area::text";
    private const string BookingJoins = """
        LEFT JOIN users u ON u.user_id = r.user_id
        LEFT JOIN seats s ON s.seat_id = r.seat_id
        LEFT JOIN libraries l ON l.library_id = s.library_id
        """;

    internal async Task<ApiResult<PageResult<AdminReservationResponse>>> ListAdminAsync(string? status, DateOnly? from,
        DateOnly? to, int page, int size, bool english, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"""
            WITH matching AS (SELECT * FROM reservations WHERE {BookingConditions})
            SELECT {AdminBookingColumns}, counts.total
            FROM (SELECT count(*) AS total FROM matching) counts LEFT JOIN (
                SELECT * FROM matching ORDER BY created_at DESC, reservation_id LIMIT @limit OFFSET @offset
            ) r ON TRUE
            {BookingJoins}
            ORDER BY r.created_at DESC, r.reservation_id
            """);
        BindBookingFilter(command, null, null, status, from, to);
        return await command.ReadPageAsync(page, size, reader => ReadAdminBooking(reader, english), ct);
    }

    internal async Task<ApiResult<AdminReservationResponse>> GetAdminAsync(Guid id, bool english, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"""
            SELECT {AdminBookingColumns} FROM reservations r {BookingJoins}
            WHERE r.reservation_id = @id
            """);
        command.Bind("id", NpgsqlDbType.Uuid, id);
        await using var reader = await command.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct)
            ? ApiResult<AdminReservationResponse>.Success(ReadAdminBooking(reader, english))
            : ApiResult<AdminReservationResponse>.Failure("A0410", english ? "Reservation not found" : "预约不存在");
    }

    internal async Task<ApiResult<byte[]>> ExportAsync(Guid? owner, string? status, DateOnly? from, DateOnly? to,
        bool admin, bool english, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"""
            SELECT {AdminBookingColumns}
            FROM (
                SELECT * FROM reservations WHERE {BookingConditions}
                ORDER BY created_at DESC, reservation_id LIMIT @limit
            ) r
            {BookingJoins}
            ORDER BY r.created_at DESC, r.reservation_id
            """);
        BindBookingFilter(command, owner, null, status, from, to);
        command.Bind("limit", NpgsqlDbType.Integer, ExportLimit + 1);
        var rows = new List<AdminReservationResponse>();
        await using (var reader = await command.ExecuteReaderAsync(ct))
        {
            while (await reader.ReadAsync(ct))
            {
                if (rows.Count == ExportLimit)
                    return ApiResult<byte[]>.Failure("A0420", english ? "Export limit exceeded (5,000 records)" : "导出数据量超过上限（5000条）");
                rows.Add(ReadAdminBooking(reader, english));
            }
        }
        return ApiResult<byte[]>.Success(ReservationWorkbook.Create(rows, admin, english, ct));
    }

    private static AdminReservationResponse ReadAdminBooking(NpgsqlDataReader reader, bool english)
    {
        var booking = ReadBooking(reader);
        return new(booking.Id, booking.UserId, reader.GetString(14), reader.GetString(15),
            booking.Slot.SeatId, reader.GetString(16), reader.GetString(17), reader.GetInt16(18),
            booking.Slot.Date, booking.Slot.Start, booking.Slot.End, reader.GetString(19), booking.Status,
            booking.CheckinAt, booking.CancelledAt, booking.CreatedAt, CancelReason(booking, english),
            booking.CompletedAt, booking.ParentId, booking.CancelReasonType);
    }

    internal string ExportFileName(bool admin)
    {
        var date = DateOnly.FromDateTime(BusinessTime.ToLocal(clock.GetUtcNow()).DateTime);
        return FormattableString.Invariant($"reservations{(admin ? "-admin" : "")}-{date:yyyy-MM-dd}.xlsx");
    }
}
