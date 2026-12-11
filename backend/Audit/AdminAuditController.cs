using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Npgsql;

namespace LibSeat.Api;

[ApiController]
[Authorize(Roles = "ADMIN")]
[Route("api/v1/admin")]
public sealed class AdminAuditController(NpgsqlDataSource dataSource) : ControllerBase
{
    [HttpGet("audit-logs")]
    public async Task<ApiResult<PageResult<AuditLogResponse>>> AuditLogs([FromQuery] Guid? adminId,
        [FromQuery] int page = 1, [FromQuery] int pageSize = 20, CancellationToken ct = default)
    {
        string? Filter(string name) => Request.Query[name].FirstOrDefault();
        var dateFrom = Filter("dateFrom");
        var dateTo = Filter("dateTo");
        if (!AdminAudit.TryBoundary(dateFrom, false, out var from, out _) ||
            !AdminAudit.TryBoundary(dateTo, true, out var to, out var exclusive))
            return ApiResult<PageResult<AuditLogResponse>>.InvalidFormat(Request);
        if (!ApiQuery.ValidPage(page, pageSize))
            return ApiResult<PageResult<AuditLogResponse>>.Failure("A0400", ApiQuery.InvalidPageMessage);
        return await AdminAudit.ListAsync(dataSource, adminId, Filter("targetType"), Filter("targetId"), from, to, exclusive, page, pageSize, ct);
    }
}
