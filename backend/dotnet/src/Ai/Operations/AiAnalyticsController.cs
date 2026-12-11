using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Authorize(Roles = "ADMIN")]
[Route("api/v1/admin/ai")]
public sealed class AiAnalyticsController(AnalyticsService analytics) : ControllerBase
{
    private const AiPurpose Purpose = AiPurpose.Analytics;
    private AiSettings Settings => HttpContext.RequestServices.GetRequiredService<AiSettings>();
    private AiConversations Conversations => HttpContext.RequestServices.GetRequiredService<AiConversations>();
    private UserProfileResponse Profile => JwtAuthentication.CurrentProfile(HttpContext);
    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpGet("status")]
    public Task<ApiResult<object>> Status(CancellationToken ct) => ExecuteAsync(() => new
    {
        Settings.Enabled,
        AnalyticsEnabled = HttpContext.RequestServices.GetRequiredService<AnalyticsConnection>().Enabled,
        AnalyticsMode = "online"
    }, ct, requireAi: false);

    [HttpPost("conversations")]
    public Task<ApiResult<object>> Create(CancellationToken ct) => ExecuteAsync(() => Conversations.Create(Profile, Purpose), ct);

    [HttpGet("conversations/{id}")]
    public Task<ApiResult<object>> Get(string id, CancellationToken ct) =>
        WithIdAsync(id, conversation => Conversations.Read(Profile, conversation, Purpose), ct);

    [HttpDelete("conversations/{id}")]
    public Task<ApiResult<object>> Delete(string id, CancellationToken ct) => WithIdAsync(id, conversation =>
    {
        Conversations.Delete(Profile, conversation, Purpose);
        return null;
    }, ct);

    [HttpPost("conversations/{id}/cancel")]
    public Task<ApiResult<object>> Cancel(string id, AiController.CancelRequest body, CancellationToken ct)
    {
        if (body.RequestId is not { } request)
            return Task.FromResult(ApiResult<object>.MissingFields(Request, ["requestId"], notBlank: false));
        return WithIdAsync(id, conversation =>
        {
            Conversations.Cancel(Profile, conversation, request, Purpose);
            return null;
        }, ct);
    }

    [HttpPost("conversations/{id}/messages")]
    public async Task<IActionResult> Message(string id, AiController.MessageRequest body, CancellationToken ct)
    {
        if (!ApiQuery.TryId(id, out var conversation)) return Ok(ApiResult<object>.InvalidFormat(Request));
        var validation = new RequestValidation(English);
        validation.Required("message", body.Message);
        validation.Size("message", body.Message, 2000);
        if (validation.Result<object>() is { } error) return Ok(error);

        var result = await ExecuteAsync(() => Conversations.Begin(Profile, conversation, body.Message!, Purpose), ct);
        if (result.Data is not AiLease lease) return Ok(result);
        await HttpContext.RequestServices.GetRequiredService<AiChatService>().StreamAsync(HttpContext, lease, English);
        return new EmptyResult();
    }

    private Task<ApiResult<object>> WithIdAsync(string id, Func<Guid, object?> action, CancellationToken ct) =>
        ApiQuery.TryId(id, out var conversation) ? ExecuteAsync(() => action(conversation), ct)
            : Task.FromResult(ApiResult<object>.InvalidFormat(Request));

    private async Task<ApiResult<object>> ExecuteAsync(Func<object?> operation, CancellationToken ct, bool requireAi = true)
    {
        try
        {
            if (requireAi && !Settings.Enabled) throw new AiFailure("C0002", "aiService.message");
            await analytics.RequireAdminAsync(Profile.Id, ct);
            return ApiResult<object>.Success(operation());
        }
        catch (AnalyticsFailure failure)
        {
            Conversations.InvalidateAnalytics(Profile.Id);
            return failure.Result<object>(English);
        }
        catch (AiFailure failure) { return failure.Result<object>(English); }
    }
}
