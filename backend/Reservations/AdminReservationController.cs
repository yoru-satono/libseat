using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Authorize(Roles = "ADMIN")]
[Route("api/v1/admin/reservations")]
public sealed class AdminReservationController(ReservationService reservations) : ControllerBase
{
    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpGet]
    public async Task<ApiResult<PageResult<AdminReservationResponse>>> List([FromQuery] string? status,
        [FromQuery] string? dateFrom, [FromQuery] string? dateTo,
        [FromQuery] int page = 1, [FromQuery] int pageSize = 20, CancellationToken ct = default)
    {
        if (!ReservationController.TryFilter(status, dateFrom, dateTo, out var from, out var to))
            return ApiResult<PageResult<AdminReservationResponse>>.InvalidFormat(Request);
        if (!ApiQuery.ValidPage(page, pageSize))
            return ApiResult<PageResult<AdminReservationResponse>>.Failure("A0400", ApiQuery.InvalidPageMessage);
        return await reservations.ListAdminAsync(status, from, to, page, pageSize, English, ct);
    }

    [HttpGet("{reservationId}")]
    public async Task<ApiResult<AdminReservationResponse>> Get(string reservationId, CancellationToken ct) =>
        ApiQuery.TryId(reservationId, out var id) ? await reservations.GetAdminAsync(id, English, ct)
            : ApiResult<AdminReservationResponse>.InvalidFormat(Request);

    [HttpDelete("{reservationId}")]
    public async Task<ApiResult<ReservationResponse>> Cancel(string reservationId, CancellationToken ct) =>
        ApiQuery.TryId(reservationId, out var id) ? await reservations.AdminCancelAsync(AdminActor.From(HttpContext), id, English, ct)
            : ApiResult<ReservationResponse>.InvalidFormat(Request);

    [HttpGet("export")]
    public async Task<IActionResult> Export([FromQuery] Guid? userId, [FromQuery] string? status,
        [FromQuery] string? dateFrom, [FromQuery] string? dateTo, CancellationToken ct)
    {
        if (!ReservationController.TryFilter(status, dateFrom, dateTo, out var from, out var to))
            return Ok(ApiResult<object>.InvalidFormat(Request));
        var result = await reservations.ExportAsync(userId, status, from, to, admin: true, English, ct);
        return result.Data is { } workbook
            ? File(workbook, ReservationWorkbook.ContentType, reservations.ExportFileName(admin: true))
            : Ok(result);
    }
}
