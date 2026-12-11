using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Npgsql;

namespace LibSeat.Api;

[ApiController]
[Authorize(Roles = "ADMIN")]
[Route("api/v1/admin/ai/reports")]
public sealed class AiReportController : ControllerBase
{
    private AiReportService Reports => HttpContext.RequestServices.GetRequiredService<AiReportService>();
    private Guid Owner => JwtAuthentication.CurrentProfile(HttpContext).Id;
    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpPost]
    public Task<IActionResult> Create(AiReportRequest request, CancellationToken ct) =>
        ExecuteAsync(async () => Ok(ApiResult<object>.Success(await Reports.CreateAsync(Owner, request, English, ct))));

    [HttpGet]
    public Task<IActionResult> List(CancellationToken ct, int page = 1, int pageSize = 20) =>
        ExecuteAsync(async () => Ok(ApiResult<object>.Success(await Reports.ListAsync(Owner, page, pageSize, ct))));

    [HttpGet("{id}")]
    public Task<IActionResult> Get(string id, CancellationToken ct) => WithIdAsync(id,
        async key => Ok(ApiResult<object>.Success(await Reports.GetAsync(Owner, key, ct))));

    [HttpDelete("{id}")]
    public Task<IActionResult> Delete(string id, CancellationToken ct) => WithIdAsync(id, async key =>
    {
        await Reports.DeleteAsync(Owner, key, ct);
        return Ok(ApiResult<object>.Success(null));
    });

    [HttpGet("{id}/pdf")]
    public Task<IActionResult> Pdf(string id, CancellationToken ct) => WithIdAsync(id, async key =>
    {
        var report = await Reports.GetAsync(Owner, key, ct);
        if (report.Status != "READY" || !report.Supported || report.Document is null)
            throw new AiFailure("A0400", "aiReportPdf.message");
        var bytes = AiReportPdf.Render(report);
        await Reports.GetAsync(Owner, key, ct);
        Response.Headers.CacheControl = "no-store";
        return File(bytes, "application/pdf", $"libseat-weekly-{report.Query.WeekStart:yyyy-MM-dd}-{report.Id}.pdf");
    });

    private Task<IActionResult> WithIdAsync(string id, Func<Guid, Task<IActionResult>> work) =>
        ApiQuery.TryId(id, out var key) ? ExecuteAsync(() => work(key))
            : Task.FromResult<IActionResult>(Ok(ApiResult<object>.InvalidFormat(Request)));

    private async Task<IActionResult> ExecuteAsync(Func<Task<IActionResult>> work)
    {
        try { return await work(); }
        catch (AiFailure error) { return Ok(error.Result<object>(English)); }
        catch (AnalyticsFailure error) { return Ok(error.Result<object>(English)); }
        catch (PostgresException error) when (error.SqlState is PostgresErrorCodes.UndefinedTable or PostgresErrorCodes.UndefinedColumn)
        {
            return Ok(new AiFailure("C0002", "aiReportService.message11").Result<object>(English));
        }
    }
}
