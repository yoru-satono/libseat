using System.Text.Json;
using System.Text.Json.Serialization;

namespace LibSeat.Api;

internal sealed record AiActionSeat(Guid Id, Guid LibraryId, string LibraryName, string SeatNo, short Floor, string Area,
    bool HasPower, bool HasComputer, bool HasWindow);
internal sealed record AiActionTarget(AiActionSeat Seat, Guid? ReservationId, DateOnly Date, TimeOnly StartTime, TimeOnly EndTime);

internal sealed record AiActionError(string Code, string Message,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? Reason = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] IReadOnlyDictionary<string, object>? Details = null)
{
    internal static AiActionError From<T>(ApiResult<T> result) where T : class =>
        new(result.Code, result.Message, result.Reason, result.Details);

    internal ApiResult<object> ToResult() => ApiResult<object>.Failure(Code, Message) with { Reason = Reason, Details = Details };
}

internal sealed record AiActionView(Guid Id, Guid ConversationId, string Type, string Status, AiActionTarget Target,
    DateTimeOffset CreatedAt, DateTimeOffset ExpiresAt, DateTimeOffset? CompletedAt, ReservationResponse? Result, AiActionError? Error);

internal sealed class AiActionRejected(AiActionError error, string? template = null, bool? english = null) : Exception(error.Message)
{
    internal AiActionError Error { get; } = error;
    internal string? Template { get; } = template;
    internal bool? English { get; } = english;
}

internal sealed record AiActionSelection(string Type, ReservationSlot Slot, Guid? ReservationId)
{
    internal static AiActionSelection Resolve(string type, AiQueryResult? source, Guid target)
    {
        if (source is not null && type == "CREATE" && source.Type == "searchAvailableSeats" &&
            source.Data is PageResult<object> seats &&
            JsonSerializer.SerializeToElement(seats.Items, AiText.Wire).EnumerateArray().Any(seat => seat.GetProperty("id").GetGuid() == target))
        {
            var query = JsonSerializer.SerializeToElement(source.Query, AiText.Wire);
            if (ApiLocalTime.TryParse(query.GetProperty("startTime").GetString(), out var start) &&
                ApiLocalTime.TryParse(query.GetProperty("endTime").GetString(), out var end))
                return new(type, new(target, DateOnly.ParseExact(query.GetProperty("date").GetString()!, "yyyy-MM-dd",
                    System.Globalization.CultureInfo.InvariantCulture), start, end), null);
        }
        if (type == "CANCEL")
        {
            var reservation = source switch
            {
                { Type: "getMyReservation", Data: ReservationResponse row } when row.Id == target => row,
                { Type: "listMyReservations", Data: PageResult<ReservationResponse> page } => page.Items.FirstOrDefault(row => row.Id == target),
                _ => null
            };
            if (reservation is not null)
                return new(type, new(reservation.SeatId, reservation.Date, reservation.StartTime, reservation.EndTime), target);
        }
        throw new AiFailure("A0400", "aiActionSelection.message");
    }
}
