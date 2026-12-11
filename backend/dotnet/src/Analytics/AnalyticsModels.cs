namespace LibSeat.Api;

public sealed record AnalyticsLibrary(Guid Id, string Name);
public sealed record AnalyticsLocation(Guid LibraryId, int Floor, string Area);
public sealed record AnalyticsFilters(IReadOnlyList<AnalyticsLibrary> Libraries, IReadOnlyList<AnalyticsLocation> Locations);
public sealed record AnalyticsMetadata(string ContractVersion, string MetricVersion, string Source, string Timezone,
    DateTimeOffset AsOf, DateTimeOffset QueriedAt);
public sealed record AnalyticsFilter(Guid? LibraryId, string? LibraryName, int? Floor, string? Area);
public sealed record AnalyticsIssue(string Code, long Count);
public sealed record AnalyticsQuality(string Status, IReadOnlyList<AnalyticsIssue> Issues);
public sealed record AnalyticsMetrics(long RootReservationCount, long CheckedRootCount, long NoShowRootCount,
    long ActiveRootCount, long CancelledRootCount, long UsageSeconds, decimal UsageMinutes, long ConvertedWaitlistCount,
    long ExpiredWaitlistCount, long PendingWaitlistCount, long CheckinNumerator, long CheckinDenominator, decimal? CheckinRate,
    long NoShowNumerator, long NoShowDenominator, decimal? NoShowRate, long WaitlistNumerator, long WaitlistDenominator,
    decimal? WaitlistConversionRate, long CheckedInUserCount, decimal? UsageMinutesPerCheckedInUser,
    long RootCancellationNumerator, long RootCancellationDenominator, decimal? RootCancellationRate);
public sealed record AnalyticsDay(DateOnly BusinessDate, string PeriodStatus, string DataStatus, AnalyticsMetrics Metrics);
public sealed record AnalyticsBucket(DateOnly DateFrom, DateOnly DateTo, string PeriodStatus, string DataStatus, AnalyticsMetrics Metrics);
public sealed record AnalyticsPeriod(DateOnly DateFrom, DateOnly DateTo, string PeriodStatus, string DataStatus,
    AnalyticsQuality Quality, AnalyticsMetrics Summary, IReadOnlyList<AnalyticsDay> Daily,
    string Granularity, IReadOnlyList<AnalyticsBucket> Buckets);
public sealed record AnalyticsHour(DateOnly BusinessDate, int Hour, long UsageSeconds);
public sealed record AnalyticsDashboard(AnalyticsMetadata Metadata, AnalyticsFilter Filter, AnalyticsPeriod Period,
    IReadOnlyList<AnalyticsHour> Hours);

internal sealed record AnalyticsQuery(DateOnly From, DateOnly To, Guid? LibraryId = null, int? Floor = null,
    string? Area = null, string Granularity = "DAY");

internal sealed class AnalyticsFailure(string code, string? reason, IReadOnlyDictionary<string, object>? details = null) : Exception
{
    internal string Code { get; } = code;
    internal string? Reason { get; } = reason;

    internal ApiResult<T> Result<T>(bool english) where T : class
    {
        if (Code is "A0301" or "A0601" or "A0603") return ApiResult<T>.AuthFailure(Code, english);
        var message = Code switch
        {
            "A0400" => english ? "Request validation failed" : "请求参数校验失败",
            "A0410" => english ? "Resource not found" : "资源不存在",
            _ => english ? "Service temporarily unavailable" : "服务暂时不可用"
        };
        return ApiResult<T>.Failure(Code, message) with { Reason = Reason, Details = details };
    }

    internal static AnalyticsFailure Unavailable(string reason) => new("C0002", reason);
}
