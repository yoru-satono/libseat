using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Npgsql;

namespace LibSeat.Api;

[ApiController]
[Authorize(Roles = "ADMIN")]
[Route("api/v1/admin")]
public sealed class AdminController(AccountWorkflow accounts, NpgsqlDataSource dataSource) : ControllerBase
{
    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpGet("users")]
    public async Task<ApiResult<PageResult<AdminUserResponse>>> Users([FromQuery] string? keyword, [FromQuery] string? role,
        [FromQuery] string? status, [FromQuery] int page = 1, [FromQuery] int pageSize = 20, CancellationToken ct = default)
    {
        if (!ValidRole(role) || !ValidUserStatus(status)) return ApiResult<PageResult<AdminUserResponse>>.InvalidFormat(Request);
        if (!ApiQuery.ValidPage(page, pageSize)) return InvalidPage<AdminUserResponse>();
        return await accounts.ListUsersAsync(keyword, role, status, page, pageSize, ct);
    }

    [HttpGet("users/{userId}")]
    public async Task<ApiResult<AdminUserResponse>> UserDetails(string userId, CancellationToken ct) =>
        ApiQuery.TryId(userId, out var id) ? await accounts.GetUserAsync(id, English, ct) : ApiResult<AdminUserResponse>.InvalidFormat(Request);

    [HttpPatch("users/{userId}")]
    public async Task<ApiResult<AdminUserResponse>> UpdateUser(string userId, UpdateUserRequest request, CancellationToken ct)
    {
        if (!ApiQuery.TryId(userId, out var id) || !ValidRole(request.Role) || !ValidUserStatus(request.Status))
            return ApiResult<AdminUserResponse>.InvalidFormat(Request);
        var validation = new RequestValidation(English);
        validation.Password("newPassword", request.NewPassword);
        return validation.Result<AdminUserResponse>() ?? await accounts.UpdateUserAsync(AdminActor.From(HttpContext), id, request, English, ct);
    }

    [HttpGet("change-requests")]
    public async Task<ApiResult<PageResult<AdminChangeRequestResponse>>> ChangeRequests(
        [FromQuery] int page = 1, [FromQuery] int pageSize = 20, CancellationToken ct = default) =>
        ApiQuery.ValidPage(page, pageSize) ? await accounts.ListPendingRequestsAsync(page, pageSize, ct) : InvalidPage<AdminChangeRequestResponse>();

    [HttpPatch("change-requests/{requestId}")]
    public async Task<ApiResult<AdminChangeRequestResponse>> Review(string requestId, HandleChangeRequest request, CancellationToken ct)
    {
        if (!ApiQuery.TryId(requestId, out var id) || request.Action is not (null or "PENDING" or "APPROVED" or "REJECTED"))
            return ApiResult<AdminChangeRequestResponse>.InvalidFormat(Request);
        var validation = new RequestValidation(English);
        validation.NotNull("action", request.Action);
        validation.Size("handleNote", request.HandleNote, 255);
        if (request.Action is not ("APPROVED" or "REJECTED"))
            validation.InvalidValue("validAction", "Choose Approve or Reject.", "只允许批准或拒绝");
        return validation.Result<AdminChangeRequestResponse>() ?? await accounts.ReviewAsync(AdminActor.From(HttpContext), id, request, English, ct);
    }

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
        if (!ApiQuery.ValidPage(page, pageSize)) return InvalidPage<AuditLogResponse>();
        return await AdminAudit.ListAsync(dataSource, adminId, Filter("targetType"), Filter("targetId"), from, to, exclusive, page, pageSize, ct);
    }

    private static bool ValidRole(string? role) => role is null or "STUDENT" or "TEACHER" or "ADMIN";

    private static bool ValidUserStatus(string? status) => status is null or "INACTIVE" or "ACTIVE" or "LOCKED" or "SUSPENDED";

    private static ApiResult<PageResult<T>> InvalidPage<T>() =>
        ApiResult<PageResult<T>>.Failure("A0400", ApiQuery.InvalidPageMessage);
}
