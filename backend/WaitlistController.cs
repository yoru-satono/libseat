using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

public sealed record WaitlistResponse(Guid Id, Guid SeatId, string SeatNo, string LibraryName, short Floor, string Area,
    DateOnly Date, TimeOnly StartTime, TimeOnly EndTime, string Status, DateTimeOffset? NotifiedAt,
    DateTimeOffset ExpiresAt, DateTimeOffset CreatedAt, TimeOnly? OfferedStartTime, TimeOnly? OfferedEndTime);

[ApiController]
[Authorize]
[Route("api/v1/waitlists")]
public sealed class WaitlistController(ReservationService reservations) : ControllerBase
{
    [HttpPost]
    public Task<ApiResult<WaitlistResponse>> Join(ReservationSlotRequest request, CancellationToken cancellationToken)
    {
        if (request.Validate<WaitlistResponse>(Request, out var slot) is { } error) return Task.FromResult(error);
        return reservations.JoinWaitlistAsync(UserId, slot!, English, cancellationToken);
    }

    [HttpGet]
    public Task<ApiResult<PageResult<WaitlistResponse>>> List([FromQuery] string? status, [FromQuery] int? page,
        [FromQuery] int? pageSize, CancellationToken cancellationToken)
    {
        if (status is not (null or "WAITING" or "NOTIFIED" or "EXPIRED" or "CONVERTED"))
            return Task.FromResult(ApiResult<PageResult<WaitlistResponse>>.InvalidFormat(Request));

        var number = page ?? 1;
        var size = pageSize ?? 20;
        if (number < 1 || size is < 1 or > 100)
            return Task.FromResult(ApiResult<PageResult<WaitlistResponse>>.Failure("A0400", "page >= 1, 1 <= pageSize <= 100"));

        return reservations.ListWaitlistsAsync(UserId, status, number, size, cancellationToken);
    }

    [HttpPost("{waitlistId}/convert")]
    public Task<ApiResult<ReservationResponse>> Convert(string waitlistId, CancellationToken cancellationToken) =>
        TryId(waitlistId, out var id) ? reservations.ConfirmWaitlistAsync(UserId, id, English, cancellationToken)
            : Task.FromResult(ApiResult<ReservationResponse>.InvalidFormat(Request));

    [HttpDelete("{id}")]
    public Task<ApiResult<object>> Cancel(string id, CancellationToken cancellationToken) =>
        TryId(id, out var waitlistId) ? reservations.CancelWaitlistAsync(UserId, waitlistId, English, cancellationToken)
            : Task.FromResult(ApiResult<object>.InvalidFormat(Request));

    private Guid UserId => JwtAuthentication.CurrentProfile(HttpContext).Id;
    private bool English => ApiLanguage.PreferEnglish(Request);
    private static bool TryId(string value, out Guid id) => Guid.TryParseExact(value, "D", out id) && value.Length == 36;
}
