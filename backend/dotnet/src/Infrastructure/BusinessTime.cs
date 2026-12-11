namespace LibSeat.Api;

internal static class BusinessTime
{
    internal static readonly TimeZoneInfo Zone = TimeZoneInfo.FindSystemTimeZoneById("Asia/Shanghai");

    internal static DateTimeOffset ToLocal(DateTimeOffset instant) => TimeZoneInfo.ConvertTime(instant, Zone);

    internal static DateTimeOffset AtLocal(DateTime local) => new(local, Zone.GetUtcOffset(local));
}
