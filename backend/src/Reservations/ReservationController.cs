using System.Globalization;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.Mvc.ModelBinding;

namespace LibSeat.Api;

public sealed record ReservationResponse(
    Guid Id, Guid SeatId, string SeatNo, string LibraryName, short Floor, string Area,
    DateOnly Date, TimeOnly StartTime, TimeOnly EndTime, string Status,
    DateTimeOffset? CheckinAt, DateTimeOffset? CancelledAt, string? CancelReason, DateTimeOffset CreatedAt,
    DateTimeOffset? CompletedAt, Guid? ParentId, bool CanCancel, bool CanCheckin, bool CanRenew, bool CanCheckout,
    string? CancelReasonType);

[ApiController]
[Authorize]
[Route("api/v1/reservations")]
public sealed class ReservationController(ReservationService reservations) : ControllerBase
{
    public sealed record CancelRequest(string? CancelReason);
    public sealed record CheckinRequest(string? QrToken);
    public sealed record RenewRequest(string? NewEndTime);

    [HttpGet]
    public Task<ApiResult<PageResult<ReservationResponse>>> List([FromQuery] string? status, [FromQuery] string? dateFrom,
        [FromQuery] string? dateTo, [FromQuery] int? page, [FromQuery] int? pageSize, CancellationToken cancellationToken)
    {
        if (!TryFilter(status, dateFrom, dateTo, out var from, out var to))
        {
            return Task.FromResult(ApiResult<PageResult<ReservationResponse>>.InvalidFormat(Request));
        }

        var number = page ?? 1;
        var size = pageSize ?? 20;
        if (!ApiQuery.ValidPage(number, size))
        {
            return Task.FromResult(ApiResult<PageResult<ReservationResponse>>.Failure("A0400", ApiQuery.InvalidPageMessage));
        }

        return reservations.ListAsync(UserId, status, from, to, number, size, English, cancellationToken);
    }

    [HttpGet("export")]
    public async Task<IActionResult> Export([FromQuery] string? status, [FromQuery] string? dateFrom,
        [FromQuery] string? dateTo, CancellationToken cancellationToken)
    {
        if (!TryFilter(status, dateFrom, dateTo, out var from, out var to))
            return Ok(ApiResult<object>.InvalidFormat(Request));
        var result = await reservations.ExportAsync(UserId, status, from, to, admin: false, English, cancellationToken);
        return result.Data is { } workbook
            ? File(workbook, ReservationWorkbook.ContentType, reservations.ExportFileName(admin: false))
            : Ok(result);
    }

    [HttpGet("{reservationId}")]
    public Task<ApiResult<ReservationResponse>> Get(string reservationId, CancellationToken cancellationToken) =>
        ApiQuery.TryId(reservationId, out var id) ? reservations.GetAsync(UserId, id, English, cancellationToken) : InvalidFormat();

    [HttpDelete("{reservationId}")]
    public Task<ApiResult<ReservationResponse>> Cancel(string reservationId,
        [FromBody(EmptyBodyBehavior = EmptyBodyBehavior.Allow)] CancelRequest? request, CancellationToken cancellationToken)
    {
        if (!ApiQuery.TryId(reservationId, out var id)) return InvalidFormat();
        if (request?.CancelReason?.Length > 200)
        {
            var message = English ? "size must be between 0 and 200" : "长度必须在 0 到 200 之间";
            return Task.FromResult(ApiResult<ReservationResponse>.Failure("A0400", message) with
            {
                FieldErrors = [new("cancelReason", "SIZE_OUT_OF_RANGE", message)
                {
                    Details = new Dictionary<string, object> { ["minLength"] = 0, ["maxLength"] = 200 }
                }]
            });
        }

        return reservations.CancelAsync(UserId, id, request?.CancelReason, English, cancellationToken);
    }

    [HttpPost("{reservationId}/checkin")]
    public Task<ApiResult<ReservationResponse>> Checkin(string reservationId, CheckinRequest request, CancellationToken cancellationToken)
    {
        if (!ApiQuery.TryId(reservationId, out var id)) return InvalidFormat();
        if (string.IsNullOrWhiteSpace(request.QrToken))
            return Task.FromResult(ApiResult<ReservationResponse>.MissingFields(Request, ["qrToken"]));
        return reservations.CheckinAsync(UserId, id, request.QrToken, English, cancellationToken);
    }

    [HttpPost("{reservationId}/renew")]
    public Task<ApiResult<ReservationResponse>> Renew(string reservationId, RenewRequest request, CancellationToken cancellationToken)
    {
        if (!ApiQuery.TryId(reservationId, out var id)) return InvalidFormat();
        var value = TrimOrNull(request.NewEndTime);
        if (value is null)
            return Task.FromResult(ApiResult<ReservationResponse>.MissingFields(Request, ["newEndTime"], notBlank: false));
        return ApiLocalTime.TryParse(value, out var end)
            ? reservations.RenewAsync(UserId, id, end, English, cancellationToken) : InvalidFormat();
    }

    [HttpPost("{reservationId}/checkout")]
    public Task<ApiResult<ReservationResponse>> Checkout(string reservationId, CancellationToken cancellationToken) =>
        ApiQuery.TryId(reservationId, out var id) ? reservations.CheckoutAsync(UserId, id, English, cancellationToken) : InvalidFormat();

    [HttpPost]
    public Task<ApiResult<ReservationResponse>> Create(ReservationSlotRequest request, CancellationToken cancellationToken)
    {
        if (request.Validate<ReservationResponse>(Request, out var slot) is { } error) return Task.FromResult(error);
        return reservations.CreateAsync(UserId, slot!, English, cancellationToken);
    }

    private Guid UserId => JwtAuthentication.CurrentProfile(HttpContext).Id;
    private bool English => ApiLanguage.PreferEnglish(Request);

    private Task<ApiResult<ReservationResponse>> InvalidFormat() => Task.FromResult(ApiResult<ReservationResponse>.InvalidFormat(Request));

    internal static bool TryFilter(string? status, string? dateFrom, string? dateTo, out DateOnly? from, out DateOnly? to)
    {
        to = null;
        return ApiQuery.TryOptionalDate(dateFrom, out from) && ApiQuery.TryOptionalDate(dateTo, out to) &&
            status is null or "ACTIVE" or "CHECKED_IN" or "IN_USE" or "COMPLETED" or "CANCELLED" or "NO_SHOW";
    }

    private static string? TrimOrNull(string? value) => string.IsNullOrWhiteSpace(value) ? null : value.Trim();
}

public sealed record ReservationSlotRequest(string? SeatId, string? Date, string? StartTime, string? EndTime)
{
    internal ApiResult<T>? Validate<T>(HttpRequest request, out ReservationSlot? slot) where T : class
    {
        slot = null;
        var seatValue = TrimOrNull(SeatId);
        var dateValue = TrimOrNull(Date);
        var startValue = TrimOrNull(StartTime);
        var endValue = TrimOrNull(EndTime);
        var validSeat = Guid.TryParseExact(seatValue, "D", out var seatId) && seatValue?.Length == 36;
        var validDate = DateOnly.TryParseExact(dateValue, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date);
        var validStart = ApiLocalTime.TryParse(startValue, out var start);
        var validEnd = ApiLocalTime.TryParse(endValue, out var end);
        if ((seatValue is not null && !validSeat) || (dateValue is not null && !validDate) ||
            (startValue is not null && !validStart) || (endValue is not null && !validEnd))
        {
            return ApiResult<T>.InvalidFormat(request);
        }

        if (seatValue is null || dateValue is null || startValue is null || endValue is null)
        {
            var fields = new List<string>();
            if (seatValue is null) fields.Add("seatId");
            if (dateValue is null) fields.Add("date");
            if (startValue is null) fields.Add("startTime");
            if (endValue is null) fields.Add("endTime");
            return ApiResult<T>.MissingFields(request, fields, notBlank: false);
        }

        slot = new ReservationSlot(seatId, date, start, end);
        return null;
    }

    private static string? TrimOrNull(string? value) => string.IsNullOrWhiteSpace(value) ? null : value.Trim();
}
