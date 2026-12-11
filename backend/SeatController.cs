using System.Globalization;
using Microsoft.AspNetCore.Mvc;
using Npgsql;
using static LibSeat.Api.SeatCatalog;

namespace LibSeat.Api;

public sealed record SeatResponse(
    Guid Id, Guid LibraryId, string LibraryName, string SeatNo, short Floor, string Area,
    bool HasComputer, bool HasPower, bool HasWindow, string Status, decimal? PosX, decimal? PosY,
    bool? AvailableForPeriod);

public sealed record PageResult<T>(IReadOnlyList<T> Items, long Total, int Page, int PageSize, long TotalPages);

[ApiController]
[Route("api/v1/seats")]
public sealed partial class SeatController(NpgsqlDataSource dataSource) : ControllerBase
{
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
            !ApiQuery.TryOptionalBoolean(query.HasComputer, out var hasComputer) || !ApiQuery.TryOptionalBoolean(query.HasPower, out var hasPower) ||
            !ApiQuery.TryOptionalBoolean(query.HasWindow, out var hasWindow) || !ApiQuery.TryOptionalBoolean(query.AvailableOnly, out var availableOnly))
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
        if (!ApiQuery.ValidPage(page, pageSize))
        {
            return ApiResult<PageResult<SeatResponse>>.Failure("A0400", ApiQuery.InvalidPageMessage);
        }

        return await ListSeatsAsync(dataSource, query.LibraryId, "AVAILABLE", page, pageSize, cancellationToken,
            query.Floor, query.Area, hasComputer, hasPower, hasWindow, availableOnly ?? true,
            validDate ? date : null, validStart ? start : null, validEnd ? end : null);
    }

    [HttpGet("{seatId}")]
    public async Task<ApiResult<SeatResponse>> Get([FromRoute] string seatId, CancellationToken cancellationToken)
    {
        if (!ApiQuery.TryId(seatId, out var id))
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
}
