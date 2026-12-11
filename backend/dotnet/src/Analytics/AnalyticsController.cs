using System.Globalization;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

public sealed record AnalyticsScopeParameters(string? DateFrom, string? DateTo, Guid? LibraryId, int? Floor);

[ApiController]
[Authorize(Roles = "ADMIN")]
[Route("api/v1/admin/analytics")]
public sealed class AnalyticsController(AnalyticsService service) : ControllerBase
{
    private Guid AdminId => JwtAuthentication.CurrentProfile(HttpContext).Id;
    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpGet("filters")]
    public Task<ApiResult<AnalyticsFilters>> Filters(CancellationToken ct) => service.FiltersAsync(AdminId, English, ct);

    [HttpGet("dashboard")]
    public async Task<ApiResult<AnalyticsDashboard>> Dashboard([FromQuery] AnalyticsScopeParameters scope,
        [FromQuery] string? includeHours, [FromQuery] string? granularity, CancellationToken ct)
    {
        var query = ParseScope(scope, granularity);
        if (query is null || !ApiQuery.TryOptionalBoolean(includeHours, out var hours))
            return ApiResult<AnalyticsDashboard>.InvalidFormat(Request);
        return await service.DashboardAsync(AdminId, query, hours ?? false, English, ct);
    }

    [HttpGet("comparison")]
    public async Task<ApiResult<AnalyticsComparison>> Comparison([FromQuery] AnalyticsScopeParameters scope,
        [FromQuery] string? previousFrom, [FromQuery] string? previousTo, [FromQuery] string? metric,
        [FromQuery] string? groupBy, [FromQuery] string? direction, [FromQuery] string? granularity,
        [FromQuery] string? compare, [FromQuery] string? excludeSmallSamples, CancellationToken ct)
    {
        var query = ParseScope(scope, granularity);
        groupBy = groupBy?.Trim();
        direction = direction?.Trim();
        if (query is null || !ApiQuery.TryOptionalDate(previousFrom, out var from) ||
            !ApiQuery.TryOptionalDate(previousTo, out var to) || !KnownValue(metric, out AnalyticsMetric selected) ||
            groupBy is not (null or "TOTAL" or "LIBRARY") || direction is not (null or "ASC" or "DESC") ||
            !ApiQuery.TryOptionalBoolean(compare, out var comparePeriods) ||
            !ApiQuery.TryOptionalBoolean(excludeSmallSamples, out var exclude))
            return ApiResult<AnalyticsComparison>.InvalidFormat(Request);
        return await service.CompareAsync(AdminId, query,
            new(from, to, selected, groupBy == "LIBRARY", direction != "ASC", comparePeriods ?? true, exclude ?? false), English, ct);
    }

    [HttpGet("waitlist-process")]
    public async Task<ApiResult<AnalyticsWaitlistProcess>> WaitlistProcess([FromQuery] AnalyticsScopeParameters scope, CancellationToken ct) =>
        ParseScope(scope) is { } query
            ? await service.WaitlistProcessAsync(AdminId, query, English, ct)
            : ApiResult<AnalyticsWaitlistProcess>.InvalidFormat(Request);

    [HttpGet("reservation-records")]
    public async Task<ApiResult<AnalyticsRecords>> ReservationRecords([FromQuery] AnalyticsScopeParameters scope,
        [FromQuery] string? cohort, [FromQuery] string? page, [FromQuery] string? pageSize, CancellationToken ct)
    {
        var query = ParseScope(scope);
        if (query is null || !KnownValue(cohort, out AnalyticsReservationCohort selection) ||
            ParsePagination(page, pageSize, 20) is not { } pagination)
            return ApiResult<AnalyticsRecords>.InvalidFormat(Request);
        return await service.ReservationRecordsAsync(AdminId, query, selection, pagination.Page, pagination.Size, English, ct);
    }

    [HttpGet("waitlist-records")]
    public async Task<ApiResult<AnalyticsRecords>> WaitlistRecords([FromQuery] AnalyticsScopeParameters scope,
        [FromQuery] string? cohort, [FromQuery] string? page, [FromQuery] string? pageSize, CancellationToken ct)
    {
        var query = ParseScope(scope);
        if (query is null || !KnownValue(cohort, out AnalyticsWaitlistCohort selection) ||
            ParsePagination(page, pageSize, 20) is not { } pagination)
            return ApiResult<AnalyticsRecords>.InvalidFormat(Request);
        return await service.WaitlistRecordsAsync(AdminId, query, selection, RawQuery("state"), RawQuery("reason"),
            RawQuery("conversionSource"), pagination.Page, pagination.Size, English, ct);
    }

    [HttpGet("waitlist-records/{id}/events")]
    public async Task<ApiResult<AnalyticsEvents>> WaitlistEvents(string id, [FromQuery] string? page,
        [FromQuery] string? pageSize, CancellationToken ct) =>
        ApiQuery.TryId(id, out var waitlistId) && ParsePagination(page, pageSize, 100) is { } pagination
            ? await service.WaitlistEventsAsync(AdminId, waitlistId, pagination.Page, pagination.Size, English, ct)
            : ApiResult<AnalyticsEvents>.InvalidFormat(Request);

    private AnalyticsQuery? ParseScope(AnalyticsScopeParameters scope, string? granularity = null)
    {
        granularity = granularity?.Trim();
        if (!ApiQuery.TryOptionalDate(scope.DateFrom, out var from) || from is null ||
            !ApiQuery.TryOptionalDate(scope.DateTo, out var to) || to is null ||
            granularity is not (null or "DAY" or "WEEK" or "MONTH"))
            return null;
        return new(from.Value, to.Value, scope.LibraryId, scope.Floor, RawQuery("area"), granularity ?? "DAY");
    }

    // These string filters distinguish an absent field from an explicitly empty value.
    private string? RawQuery(string name) => Request.Query[name].FirstOrDefault();

    private static (int Page, int Size)? ParsePagination(string? page, string? size, int defaultSize)
    {
        var number = 1;
        var limit = defaultSize;
        if ((page is not null && !int.TryParse(page, NumberStyles.Integer, CultureInfo.InvariantCulture, out number)) ||
            (size is not null && !int.TryParse(size, NumberStyles.Integer, CultureInfo.InvariantCulture, out limit)))
            return null;
        return (number, limit);
    }

    private static bool KnownValue<T>(string? text, out T value) where T : struct, Enum
    {
        value = default;
        return text is null || (Enum.TryParse(text, out value) && value.ToString() == text.Trim() && Enum.IsDefined(value));
    }
}
