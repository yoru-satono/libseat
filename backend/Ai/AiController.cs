using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Authorize]
[Route("api/v1/ai")]
public sealed class AiController : ControllerBase
{
    public sealed record MessageRequest(string? Message);
    public sealed record CancelRequest(Guid? RequestId);

    private AiSettings Settings => HttpContext.RequestServices.GetRequiredService<AiSettings>();
    private AiConversations Conversations => HttpContext.RequestServices.GetRequiredService<AiConversations>();
    private UserProfileResponse UserProfile => JwtAuthentication.CurrentProfile(HttpContext);
    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpGet("status")]
    public ApiResult<object> Status() => ApiResult<object>.Success(new { Settings.Enabled });

    [HttpPost("conversations")]
    public ApiResult<object> Create() => Execute(() => Conversations.Create(UserProfile));

    [HttpGet("conversations/{id}")]
    public ApiResult<object> Get(string id) => ApiQuery.TryId(id, out var conversationId)
        ? Execute(() => Conversations.Read(UserProfile, conversationId)) : ApiResult<object>.InvalidFormat(Request);

    [HttpDelete("conversations/{id}")]
    public ApiResult<object> Delete(string id)
    {
        if (!ApiQuery.TryId(id, out var conversationId)) return ApiResult<object>.InvalidFormat(Request);
        return Execute(() =>
        {
            Conversations.Delete(UserProfile, conversationId);
            return null;
        });
    }

    [HttpPost("conversations/{id}/cancel")]
    public ApiResult<object> Cancel(string id, CancelRequest request)
    {
        if (!ApiQuery.TryId(id, out var conversationId)) return ApiResult<object>.InvalidFormat(Request);
        if (request.RequestId is not { } requestId) return ApiResult<object>.MissingFields(Request, ["requestId"], notBlank: false);
        return Execute(() =>
        {
            Conversations.Cancel(UserProfile, conversationId, requestId);
            return null;
        });
    }

    [HttpPost("conversations/{id}/messages")]
    public async Task<IActionResult> Message(string id, MessageRequest request)
    {
        if (!ApiQuery.TryId(id, out var conversationId)) return Ok(ApiResult<object>.InvalidFormat(Request));
        var validation = new RequestValidation(English);
        validation.Required("message", request.Message);
        validation.Size("message", request.Message, 2000);
        if (validation.Result<object>() is { } error) return Ok(error);

        AiLease lease;
        try
        {
            RequireEnabled();
            lease = Conversations.Begin(UserProfile, conversationId, request.Message!);
        }
        catch (AiFailure failure)
        {
            return Ok(failure.Result<object>(English));
        }

        Response.Headers.CacheControl = "no-store";
        await HttpContext.RequestServices.GetRequiredService<AiChatService>().StreamAsync(HttpContext, lease, English);
        return new EmptyResult();
    }

    private ApiResult<object> Execute(Func<object?> action)
    {
        try
        {
            RequireEnabled();
            return ApiResult<object>.Success(action());
        }
        catch (AiFailure failure)
        {
            return failure.Result<object>(English);
        }
    }

    private void RequireEnabled()
    {
        if (!Settings.Enabled) throw new AiFailure("C0002", "aiService.message");
    }
}
