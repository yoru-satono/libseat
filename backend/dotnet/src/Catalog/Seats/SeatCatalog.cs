using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

internal static class SeatCatalog
{
    internal const string SeatColumns = """
        s.seat_id, s.library_id, l.name AS library_name, s.seat_no, s.floor, s.area::text AS area,
        s.has_computer, s.has_power, s.has_window, s.status::text AS status, s.pos_x, s.pos_y
        """;

    internal static async Task<ApiResult<PageResult<SeatResponse>>> ListSeatsAsync(NpgsqlDataSource dataSource,
        Guid? libraryId, string? status, int page, int pageSize, CancellationToken ct, short? floor = null,
        string? area = null, bool? hasComputer = null, bool? hasPower = null, bool? hasWindow = null,
        bool availableOnly = false, DateOnly? date = null, TimeOnly? start = null, TimeOnly? end = null)
    {
        await using var command = dataSource.CreateCommand($"""
            WITH filtered AS (
                SELECT {SeatColumns}, CASE WHEN @date IS NOT NULL THEN NOT EXISTS (
                    SELECT 1 FROM reservations r
                    WHERE r.seat_id = s.seat_id AND r.date = @date
                      AND r.start_time < @end AND r.end_time > @start
                      AND r.status IN ('ACTIVE', 'CHECKED_IN', 'IN_USE')
                ) END AS available_for_period
                FROM seats s JOIN libraries l ON l.library_id = s.library_id
                WHERE (@status IS NULL OR s.status = CAST(@status AS seat_status_t))
                  AND (@library IS NULL OR s.library_id = @library)
                  AND (@floor IS NULL OR s.floor = @floor)
                  AND (@area IS NULL OR s.area = CAST(@area AS seat_area))
                  AND (@computer IS NULL OR s.has_computer = @computer)
                  AND (@power IS NULL OR s.has_power = @power)
                  AND (@window IS NULL OR s.has_window = @window)
            ), matching AS (
                SELECT * FROM filtered WHERE NOT @only_available OR available_for_period IS DISTINCT FROM FALSE
            )
            SELECT p.*, totals.total
            FROM (SELECT count(*) AS total FROM matching) totals
            LEFT JOIN (
                SELECT * FROM matching ORDER BY floor, seat_no, seat_id LIMIT @limit OFFSET @offset
            ) p ON TRUE
            ORDER BY p.floor, p.seat_no, p.seat_id
            """);

        command.Bind("library", NpgsqlDbType.Uuid, libraryId);
        command.Bind("status", NpgsqlDbType.Text, status);
        command.Bind("floor", NpgsqlDbType.Smallint, floor);
        command.Bind("area", NpgsqlDbType.Text, area);
        command.Bind("computer", NpgsqlDbType.Boolean, hasComputer);
        command.Bind("power", NpgsqlDbType.Boolean, hasPower);
        command.Bind("window", NpgsqlDbType.Boolean, hasWindow);
        command.Bind("date", NpgsqlDbType.Date, date);
        command.Bind("start", NpgsqlDbType.Time, start);
        command.Bind("end", NpgsqlDbType.Time, end);
        command.Bind("only_available", NpgsqlDbType.Boolean, availableOnly);
        return await command.ReadPageAsync(page, pageSize, ReadSeat, ct);
    }

    internal static SeatResponse ReadSeat(NpgsqlDataReader reader) => new(
        reader.GetGuid(0), reader.GetGuid(1), reader.GetString(2), reader.GetString(3), reader.GetInt16(4),
        reader.GetString(5), reader.GetBoolean(6), reader.GetBoolean(7), reader.GetBoolean(8), reader.GetString(9),
        reader.IsDBNull(10) ? null : reader.GetDecimal(10), reader.IsDBNull(11) ? null : reader.GetDecimal(11),
        reader.IsDBNull(12) ? null : reader.GetBoolean(12));

}
