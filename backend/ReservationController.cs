using System.Globalization;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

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
public sealed class ReservationController(ReservationCreator reservations) : ControllerBase
{
    public sealed record CreateRequest(string? SeatId, string? Date, string? StartTime, string? EndTime);

    [HttpPost]
    public Task<ApiResult<ReservationResponse>> Create(CreateRequest request, CancellationToken cancellationToken)
    {
        var seatValue = TrimOrNull(request.SeatId);
        var dateValue = TrimOrNull(request.Date);
        var startValue = TrimOrNull(request.StartTime);
        var endValue = TrimOrNull(request.EndTime);
        var validSeat = Guid.TryParseExact(seatValue, "D", out var seatId) && seatValue?.Length == 36;
        var validDate = DateOnly.TryParseExact(dateValue, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date);
        var validStart = ApiLocalTime.TryParse(startValue, out var start);
        var validEnd = ApiLocalTime.TryParse(endValue, out var end);
        if ((seatValue is not null && !validSeat) || (dateValue is not null && !validDate) ||
            (startValue is not null && !validStart) || (endValue is not null && !validEnd))
        {
            return Task.FromResult(ApiResult<ReservationResponse>.InvalidFormat(Request));
        }

        if (seatValue is null || dateValue is null || startValue is null || endValue is null)
        {
            var fields = new List<string>();
            if (seatValue is null) fields.Add("seatId");
            if (dateValue is null) fields.Add("date");
            if (startValue is null) fields.Add("startTime");
            if (endValue is null) fields.Add("endTime");
            return Task.FromResult(ApiResult<ReservationResponse>.MissingFields(Request, fields, notBlank: false));
        }

        var slot = new ReservationSlot(seatId, date, start, end);
        return reservations.CreateAsync(JwtAuthentication.CurrentProfile(HttpContext).Id, slot,
            ApiLanguage.PreferEnglish(Request), cancellationToken);
    }

    private static string? TrimOrNull(string? value) => string.IsNullOrWhiteSpace(value) ? null : value.Trim();
}
