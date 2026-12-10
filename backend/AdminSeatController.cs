using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Npgsql;

namespace LibSeat.Api;

[ApiController]
[Authorize(Roles = "ADMIN")]
[Route("api/v1/admin/seats")]
public sealed class AdminSeatController(NpgsqlDataSource dataSource) : ControllerBase
{
    public sealed record SeatQrToken(string QrToken);

    [HttpGet("{id}/qr-token")]
    public async Task<ApiResult<SeatQrToken>> GetQrToken([FromRoute] string id, CancellationToken cancellationToken)
    {
        if (id.Length != 36 || !Guid.TryParseExact(id, "D", out var seatId))
        {
            return ApiResult<SeatQrToken>.InvalidFormat(Request);
        }

        await using var command = dataSource.CreateCommand("SELECT qr_token FROM seats WHERE seat_id = $1");
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = seatId });

        var result = await command.ExecuteScalarAsync(cancellationToken);
        if (result is null)
        {
            var english = ApiLanguage.PreferEnglish(Request);
            return ApiResult<SeatQrToken>.Failure("A0410", english ? "Seat not found" : "座位不存在");
        }

        if (result is not string qrToken)
        {
            throw new InvalidOperationException("The seat has no QR token.");
        }

        return ApiResult<SeatQrToken>.Success(new SeatQrToken(qrToken));
    }
}
