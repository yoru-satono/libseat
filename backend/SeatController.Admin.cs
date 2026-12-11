using System.Security.Cryptography;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Npgsql;
using NpgsqlTypes;
using static LibSeat.Api.SeatCatalog;

namespace LibSeat.Api;

public sealed record CreateSeatRequest(Guid? LibraryId, string? SeatNo, short? Floor, string? Area,
    bool? HasComputer, bool? HasPower, bool? HasWindow, decimal? PosX, decimal? PosY);

public sealed record UpdateSeatRequest(string? SeatNo, short? Floor, string? Area,
    bool? HasComputer, bool? HasPower, bool? HasWindow, string? Status, decimal? PosX, decimal? PosY);

public sealed partial class SeatController
{
    [Authorize(Roles = "ADMIN")]
    [HttpPost]
    public async Task<ApiResult<SeatResponse>> Create(CreateSeatRequest request, CancellationToken ct)
    {
        if (!ValidArea(request.Area)) return ApiResult<SeatResponse>.InvalidFormat(Request);
        var validation = new RequestValidation(ApiLanguage.PreferEnglish(Request));
        validation.NotNull("libraryId", request.LibraryId);
        validation.Required("seatNo", request.SeatNo);
        validation.Size("seatNo", request.SeatNo, 20);
        validation.NotNull("floor", request.Floor);
        validation.NotNull("area", request.Area);
        if (validation.Result<SeatResponse>() is { } error) return error;

        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        await using var library = new NpgsqlCommand("SELECT name FROM libraries WHERE library_id = @id FOR KEY SHARE", connection, transaction);
        library.Bind("id", NpgsqlDbType.Uuid, request.LibraryId);
        if (await library.ExecuteScalarAsync(ct) is not string libraryName)
            return CatalogError<SeatResponse>("A0410", "图书馆不存在", "Library not found");

        await using var insert = new NpgsqlCommand($"""
            WITH s AS (
                INSERT INTO seats (library_id, seat_no, floor, area, has_computer, has_power, has_window, pos_x, pos_y, qr_token)
                VALUES (@library, @number, @floor, CAST(@area AS seat_area), @computer, @power, @window, @x, @y, @qr)
                ON CONFLICT (library_id, seat_no) DO NOTHING RETURNING *
            )
            SELECT {SeatColumns}, NULL::boolean FROM s CROSS JOIN (SELECT @name AS name) l
            """, connection, transaction);
        insert.Bind("library", NpgsqlDbType.Uuid, request.LibraryId);
        insert.Bind("name", NpgsqlDbType.Text, libraryName);
        insert.Bind("qr", NpgsqlDbType.Text, Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(32)));
        BindSeatFields(insert, request.SeatNo, request.Floor, request.Area, request.HasComputer == true,
            request.HasPower == true, request.HasWindow == true, request.PosX, request.PosY);

        var seat = await ReadWrittenSeatAsync(insert, ct);
        if (seat is null) return DuplicateSeat();
        await transaction.CommitAsync(ct);
        return ApiResult<SeatResponse>.Success(seat);
    }

    [Authorize(Roles = "ADMIN")]
    [HttpPut("{seatId}")]
    public async Task<ApiResult<SeatResponse>> Update(string seatId, UpdateSeatRequest request, CancellationToken ct)
    {
        if (!ApiQuery.TryId(seatId, out var id) || !ValidArea(request.Area) || !ValidStatus(request.Status))
            return ApiResult<SeatResponse>.InvalidFormat(Request);
        var validation = new RequestValidation(ApiLanguage.PreferEnglish(Request));
        validation.Size("seatNo", request.SeatNo, 20);
        if (validation.Result<SeatResponse>() is { } error) return error;
        if (request.SeatNo is not null && RequestValidation.IsBlank(request.SeatNo))
            return CatalogError<SeatResponse>("A0400", "座位编号不能为空白", "Seat number is required.");
        if (request is { SeatNo: null, Floor: null, Area: null, HasComputer: null, HasPower: null, HasWindow: null,
                         Status: null, PosX: null, PosY: null })
            return await Get(seatId, ct);

        await using var command = dataSource.CreateCommand($"""
            WITH s AS (
                UPDATE seats SET seat_no = COALESCE(@number, seat_no), floor = COALESCE(@floor, floor),
                    area = COALESCE(CAST(@area AS seat_area), area), has_computer = COALESCE(@computer, has_computer),
                    has_power = COALESCE(@power, has_power), has_window = COALESCE(@window, has_window),
                    status = COALESCE(CAST(@status AS seat_status_t), status), pos_x = COALESCE(@x, pos_x), pos_y = COALESCE(@y, pos_y)
                WHERE seat_id = @id RETURNING *
            )
            SELECT {SeatColumns}, NULL::boolean FROM s JOIN libraries l ON l.library_id = s.library_id
            """);
        command.Bind("id", NpgsqlDbType.Uuid, id);
        command.Bind("status", NpgsqlDbType.Text, request.Status);
        BindSeatFields(command, request.SeatNo, request.Floor, request.Area, request.HasComputer,
            request.HasPower, request.HasWindow, request.PosX, request.PosY);
        try
        {
            var seat = await ReadWrittenSeatAsync(command, ct);
            return seat is null ? SeatNotFound<SeatResponse>() : ApiResult<SeatResponse>.Success(seat);
        }
        catch (PostgresException errorResponse) when (errorResponse.SqlState == PostgresErrorCodes.UniqueViolation &&
            errorResponse.ConstraintName == "seats_library_id_seat_no_key")
        {
            return DuplicateSeat();
        }
    }

    [Authorize(Roles = "ADMIN")]
    [HttpDelete("{seatId}")]
    public async Task<ApiResult<object>> Delete(string seatId, CancellationToken ct)
    {
        if (!ApiQuery.TryId(seatId, out var id)) return ApiResult<object>.InvalidFormat(Request);

        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        await using var seat = new NpgsqlCommand("SELECT seat_id FROM seats WHERE seat_id = @id FOR UPDATE", connection, transaction);
        seat.Bind("id", NpgsqlDbType.Uuid, id);
        if (await seat.ExecuteScalarAsync(ct) is null) return SeatNotFound<object>();

        await using var delete = new NpgsqlCommand("""
            DELETE FROM seats WHERE seat_id = @id
                AND NOT EXISTS (SELECT FROM reservations WHERE seat_id = @id)
                AND NOT EXISTS (SELECT FROM waitlists WHERE seat_id = @id)
            """, connection, transaction);
        delete.Bind("id", NpgsqlDbType.Uuid, id);
        if (await delete.ExecuteNonQueryAsync(ct) == 0)
            return CatalogError<object>("A0400", "座位存在预约或候补历史，请改为停用",
                "This seat has reservation or waitlist history. Disable it instead.");
        await transaction.CommitAsync(ct);
        return ApiResult<object>.Success(null);
    }

    internal static bool ValidStatus(string? status) => status is null or "AVAILABLE" or "UNAVAILABLE";

    private static bool ValidArea(string? area) => area is null or "QUIET" or "DISCUSSION" or "COMPUTER";

    private static async Task<SeatResponse?> ReadWrittenSeatAsync(NpgsqlCommand command, CancellationToken ct)
    {
        await using var reader = await command.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct) ? ReadSeat(reader) : null;
    }

    private static void BindSeatFields(NpgsqlCommand command, string? number, short? floor, string? area,
        bool? computer, bool? power, bool? window, decimal? x, decimal? y)
    {
        command.Bind("number", NpgsqlDbType.Text, number);
        command.Bind("floor", NpgsqlDbType.Smallint, floor);
        command.Bind("area", NpgsqlDbType.Text, area);
        command.Bind("computer", NpgsqlDbType.Boolean, computer);
        command.Bind("power", NpgsqlDbType.Boolean, power);
        command.Bind("window", NpgsqlDbType.Boolean, window);
        command.Bind("x", NpgsqlDbType.Numeric, x);
        command.Bind("y", NpgsqlDbType.Numeric, y);
    }

    private ApiResult<SeatResponse> DuplicateSeat() => CatalogError<SeatResponse>("A0503", "座位编号已存在", "This seat number already exists");

    private ApiResult<T> SeatNotFound<T>() where T : class => CatalogError<T>("A0410", "座位不存在", "Seat not found");

    private ApiResult<T> CatalogError<T>(string code, string chinese, string english) where T : class =>
        ApiResult<T>.Failure(code, ApiLanguage.PreferEnglish(Request) ? english : chinese);
}
