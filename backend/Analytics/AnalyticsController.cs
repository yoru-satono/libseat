using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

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
    public async Task<ApiResult<AnalyticsDashboard>> Dashboard([FromQuery] string? dateFrom, [FromQuery] string? dateTo,
        [FromQuery] Guid? libraryId, [FromQuery] int? floor, [FromQuery] string? area,
        [FromQuery] string? includeHours, [FromQuery] string? granularity, CancellationToken ct)
    {
        if (!ApiQuery.TryOptionalDate(dateFrom, out var from) || from is null ||
            !ApiQuery.TryOptionalDate(dateTo, out var to) || to is null ||
            !ApiQuery.TryOptionalBoolean(includeHours, out var hours) ||
            granularity is not (null or "DAY" or "WEEK" or "MONTH"))
            return ApiResult<AnalyticsDashboard>.InvalidFormat(Request);

        // Query binding treats an empty string as null. An explicitly empty area is an invalid filter.
        if (Request.Query.TryGetValue("area", out var rawArea)) area = rawArea.FirstOrDefault();
        return await service.DashboardAsync(AdminId, new(from.Value, to.Value, libraryId, floor, area, granularity ?? "DAY"),
            hours ?? false, English, ct);
    }
}
