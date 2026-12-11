using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Authorize]
[Route("api/v1/notifications")]
public sealed class NotificationController(NotificationService notifications) : ControllerBase
{
    [HttpGet]
    public Task<ApiResult<PageResult<NotificationResponse>>> List([FromQuery] string? isRead, [FromQuery] int? page,
        [FromQuery] int? pageSize, CancellationToken cancellationToken)
    {
        if (!ApiQuery.TryOptionalBoolean(isRead, out var read))
            return Task.FromResult(ApiResult<PageResult<NotificationResponse>>.InvalidFormat(Request));

        var number = page ?? 1;
        var size = pageSize ?? 20;
        if (number < 1 || size is < 1 or > 100)
            return Task.FromResult(ApiResult<PageResult<NotificationResponse>>.Failure("A0400", "page >= 1, 1 <= pageSize <= 100"));

        return notifications.ListAsync(UserId, read, number, size, English, cancellationToken);
    }

    [HttpGet("unread-count")]
    public Task<ApiResult<UnreadCount>> UnreadCount(CancellationToken cancellationToken) => notifications.UnreadCountAsync(UserId, cancellationToken);

    [HttpPatch("{id}/read")]
    public Task<ApiResult<object>> MarkRead(string id, CancellationToken cancellationToken) =>
        TryId(id, out var notificationId) ? notifications.MarkReadAsync(UserId, notificationId, English, cancellationToken) : InvalidFormat();

    [HttpPatch("read-all")]
    public Task<ApiResult<object>> MarkAllRead(CancellationToken cancellationToken) => notifications.MarkAllReadAsync(UserId, cancellationToken);

    [HttpDelete("{id}")]
    public Task<ApiResult<object>> Delete(string id, CancellationToken cancellationToken) =>
        TryId(id, out var notificationId) ? notifications.DeleteAsync(UserId, notificationId, English, cancellationToken) : InvalidFormat();

    private Guid UserId => JwtAuthentication.CurrentProfile(HttpContext).Id;
    private bool English => ApiLanguage.PreferEnglish(Request);
    private Task<ApiResult<object>> InvalidFormat() => Task.FromResult(ApiResult<object>.InvalidFormat(Request));
    private static bool TryId(string value, out Guid id) => Guid.TryParseExact(value, "D", out id) && value.Length == 36;
}
