using System.Globalization;
using Microsoft.AspNetCore.Mvc;
using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed record SeatResponse(
    Guid Id, Guid LibraryId, string LibraryName, string SeatNo, short Floor, string Area,
    bool HasComputer, bool HasPower, bool HasWindow, string Status, decimal? PosX, decimal? PosY,
    bool? AvailableForPeriod);

public sealed record PageResult<T>(IReadOnlyList<T> Items, long Total, int Page, int PageSize, long TotalPages);

[ApiController]
[Route("api/v1/seats")]
public sealed class SeatController(NpgsqlDataSource dataSource) : ControllerBase
{
    private const string SeatColumns = """
        s.seat_id, s.library_id, l.name AS library_name, s.seat_no, s.floor, s.area::text AS area,
        s.has_computer, s.has_power, s.has_window, s.status::text AS status, s.pos_x, s.pos_y
        """;

    public sealed class SeatQuery
    {
        public Guid? LibraryId { get; init; }
        public short? Floor { get; init; }
        public string? Area { get; init; }
        public string? HasComputer { get; init; }
        public string? HasPower { get; init; }
        public string? HasWindow { get; init; }
        public string? AvailableOnly { get; init; }
        public string? Date { get; init; }
        public string? StartTime { get; init; }
        public string? EndTime { get; init; }
        public int? Page { get; init; }
        public int? PageSize { get; init; }
    }

    [HttpGet]
    public async Task<ApiResult<PageResult<SeatResponse>>> List([FromQuery] SeatQuery query, CancellationToken cancellationToken)
    {
        var validDate = DateOnly.TryParseExact(query.Date, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date);
        var validStart = ApiLocalTime.TryParse(query.StartTime, out var start);
        var validEnd = ApiLocalTime.TryParse(query.EndTime, out var end);
        if ((query.Date is not null && !validDate) || (query.StartTime is not null && !validStart) ||
            (query.EndTime is not null && !validEnd) || query.Area is not (null or "QUIET" or "DISCUSSION" or "COMPUTER") ||
            !TryOptionalBoolean(query.HasComputer, out var hasComputer) || !TryOptionalBoolean(query.HasPower, out var hasPower) ||
            !TryOptionalBoolean(query.HasWindow, out var hasWindow) || !TryOptionalBoolean(query.AvailableOnly, out var availableOnly))
        {
            return ApiResult<PageResult<SeatResponse>>.InvalidFormat(Request);
        }

        if (validDate != validStart || validDate != validEnd || (validDate && start >= end))
        {
            var message = ApiLanguage.PreferEnglish(Request)
                ? "Provide a date, start time, and end time together." : "日期和完整时间段须同时提供";
            return ApiResult<PageResult<SeatResponse>>.Failure("A0400", message);
        }

        var page = query.Page ?? 1;
        var pageSize = query.PageSize ?? 20;
        if (page < 1 || pageSize is < 1 or > 100)
        {
            return ApiResult<PageResult<SeatResponse>>.Failure("A0400", "page >= 1, 1 <= pageSize <= 100");
        }

        await using var command = dataSource.CreateCommand($"""
            WITH filtered AS (
                SELECT {SeatColumns}, CASE WHEN @date IS NOT NULL THEN NOT EXISTS (
                    SELECT 1 FROM reservations r
                    WHERE r.seat_id = s.seat_id AND r.date = @date
                      AND r.start_time < @end AND r.end_time > @start
                      AND r.status IN ('ACTIVE', 'CHECKED_IN', 'IN_USE')
                ) END AS available_for_period
                FROM seats s JOIN libraries l ON l.library_id = s.library_id
                WHERE s.status = 'AVAILABLE'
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

        void Add(string name, NpgsqlDbType type, object? value) =>
            command.Parameters.Add(new NpgsqlParameter(name, type) { Value = value ?? DBNull.Value });

        Add("library", NpgsqlDbType.Uuid, query.LibraryId);
        Add("floor", NpgsqlDbType.Smallint, query.Floor);
        Add("area", NpgsqlDbType.Text, query.Area);
        Add("computer", NpgsqlDbType.Boolean, hasComputer);
        Add("power", NpgsqlDbType.Boolean, hasPower);
        Add("window", NpgsqlDbType.Boolean, hasWindow);
        Add("date", NpgsqlDbType.Date, validDate ? date : null);
        Add("start", NpgsqlDbType.Time, validStart ? start : null);
        Add("end", NpgsqlDbType.Time, validEnd ? end : null);
        Add("only_available", NpgsqlDbType.Boolean, availableOnly ?? true);
        Add("limit", NpgsqlDbType.Integer, pageSize);
        Add("offset", NpgsqlDbType.Bigint, (long)(page - 1) * pageSize);

        var items = new List<SeatResponse>();
        long total = 0;
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        while (await reader.ReadAsync(cancellationToken))
        {
            total = reader.GetInt64(13);
            if (!reader.IsDBNull(0))
            {
                items.Add(ReadSeat(reader));
            }
        }

        return ApiResult<PageResult<SeatResponse>>.Success(new(items, total, page, pageSize, (total + pageSize - 1) / pageSize));
    }

    [HttpGet("{seatId}")]
    public async Task<ApiResult<SeatResponse>> Get([FromRoute] string seatId, CancellationToken cancellationToken)
    {
        if (seatId.Length != 36 || !Guid.TryParseExact(seatId, "D", out var id))
        {
            return ApiResult<SeatResponse>.InvalidFormat(Request);
        }

        await using var command = dataSource.CreateCommand($"""
            SELECT {SeatColumns}, NULL::boolean
            FROM seats s JOIN libraries l ON l.library_id = s.library_id WHERE s.seat_id = $1
            """);
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = id });
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        if (!await reader.ReadAsync(cancellationToken))
        {
            var message = ApiLanguage.PreferEnglish(Request) ? "Seat not found" : "座位不存在";
            return ApiResult<SeatResponse>.Failure("A0410", message);
        }

        return ApiResult<SeatResponse>.Success(ReadSeat(reader));
    }

    private static SeatResponse ReadSeat(NpgsqlDataReader reader) => new(
        reader.GetGuid(0), reader.GetGuid(1), reader.GetString(2), reader.GetString(3), reader.GetInt16(4),
        reader.GetString(5), reader.GetBoolean(6), reader.GetBoolean(7), reader.GetBoolean(8), reader.GetString(9),
        reader.IsDBNull(10) ? null : reader.GetDecimal(10), reader.IsDBNull(11) ? null : reader.GetDecimal(11),
        reader.IsDBNull(12) ? null : reader.GetBoolean(12));

    private static bool TryOptionalBoolean(string? value, out bool? parsed)
    {
        parsed = value?.Trim().ToLowerInvariant() switch
        {
            "true" or "on" or "yes" or "1" => true,
            "false" or "off" or "no" or "0" => false,
            _ => null
        };
        return string.IsNullOrWhiteSpace(value) || parsed.HasValue;
    }
}
