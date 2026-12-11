using System.Text.Json;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.Mvc.ModelBinding;

namespace LibSeat.Api;

[ApiController]
[Authorize]
[Route("api/v1/ai")]
public sealed class AiController : ControllerBase
{
    public sealed record MessageRequest(string? Message);
    public sealed record CancelRequest(Guid? RequestId);
    public sealed record PrepareRequest(string? Type, Guid? SourceResultId, Guid? TargetId);

    private AiSettings Settings => HttpContext.RequestServices.GetRequiredService<AiSettings>();
    private AiConversations Conversations => HttpContext.RequestServices.GetRequiredService<AiConversations>();
    private AiActionService Actions => HttpContext.RequestServices.GetRequiredService<AiActionService>();
    private UserProfileResponse UserProfile => JwtAuthentication.CurrentProfile(HttpContext);
    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpGet("status")]
    public ApiResult<object> Status() => ApiResult<object>.Success(new { Settings.Enabled });

    [HttpPost("conversations")]
    public ApiResult<object> Create() => Execute(() => Conversations.Create(UserProfile));

    [HttpGet("conversations/{id}")]
    public async Task<ApiResult<object>> Get(string id, CancellationToken ct) => ApiQuery.TryId(id, out var conversationId)
        ? await ExecuteAsync(conversationId, async () =>
        {
            RequireEnabled();
            var view = Conversations.Read(UserProfile, conversationId);
            return view with { Actions = await Actions.HistoryAsync(UserProfile.Id, conversationId, English, ct) };
        }, ct) : ApiResult<object>.InvalidFormat(Request);

    [HttpDelete("conversations/{id}")]
    public async Task<ApiResult<object>> Delete(string id, CancellationToken ct)
    {
        if (!ApiQuery.TryId(id, out var conversationId)) return ApiResult<object>.InvalidFormat(Request);
        return await ExecuteAsync(conversationId, async () =>
        {
            RequireEnabled();
            var started = false;
            var committed = false;
            try
            {
                await Actions.CloseAsync(UserProfile.Id, conversationId, English, ct, () =>
                {
                    Conversations.BeginClose(UserProfile, conversationId);
                    started = true;
                });
                committed = true;
                return null;
            }
            finally
            {
                if (started) Conversations.EndClose(conversationId, committed);
            }
        }, ct);
    }

    [HttpPost("conversations/{id}/cancel")]
    public async Task<ApiResult<object>> Cancel(string id, CancelRequest request, CancellationToken ct)
    {
        if (!ApiQuery.TryId(id, out var conversationId)) return ApiResult<object>.InvalidFormat(Request);
        if (request.RequestId is not { } requestId) return ApiResult<object>.MissingFields(Request, ["requestId"], notBlank: false);
        return await ExecuteAsync(conversationId, () =>
        {
            RequireEnabled();
            Conversations.Cancel(UserProfile, conversationId, requestId);
            return Task.FromResult<object?>(null);
        }, ct);
    }

    [HttpPost("conversations/{id}/actions")]
    public async Task<ApiResult<object>> Prepare(string id, PrepareRequest request, CancellationToken ct)
    {
        if (!ApiQuery.TryId(id, out var conversationId)) return ApiResult<object>.InvalidFormat(Request);
        return await ExecuteAsync(conversationId, async () =>
        {
            RequireEnabled();
            var view = ReadIdle(conversationId);
            if (request.Type is not ("CREATE" or "CANCEL") || request.TargetId is not { } target || request.SourceResultId is not { } sourceId)
                throw new AiFailure("A0400", "aiActionSelection.message");
            var source = view.Messages.SelectMany(turn => turn.Results).FirstOrDefault(result => result.Id == sourceId)
                ?? throw new AiFailure("A0400", "aiActionController.message2");
            var selection = AiActionSelection.Resolve(request.Type, source, target);
            return await Actions.PrepareAsync(UserProfile.Id, UserProfile.Role == "ADMIN", conversationId,
                Guid.NewGuid(), sourceId, selection, () => ReadIdle(conversationId), English, ct);
        }, ct);
    }

    [HttpGet("actions/{id}")]
    public Task<ApiResult<object>> GetAction(string id, CancellationToken ct) => ActionResultAsync(id,
        actionId => Actions.GetAsync(UserProfile.Id, actionId, false, English, ct), ct);

    [HttpDelete("actions/{id}")]
    public Task<ApiResult<object>> DismissAction(string id, CancellationToken ct) => ActionResultAsync(id,
        actionId => Actions.GetAsync(UserProfile.Id, actionId, true, English, ct), ct);

    [HttpPost("actions/{id}/confirm")]
    public Task<ApiResult<object>> ConfirmAction(string id, [FromBody(EmptyBodyBehavior = EmptyBodyBehavior.Allow)] JsonElement body,
        CancellationToken ct)
    {
        if (body.ValueKind != JsonValueKind.Undefined && (body.ValueKind != JsonValueKind.Object || body.EnumerateObject().Any()))
            return Task.FromResult(new AiFailure("A0400", "aiActionController.message3").Result<object>(English));
        return ActionResultAsync(id, actionId => Actions.ConfirmAsync(UserProfile.Id, actionId, English, ct), ct);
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
            await CloseChangedConversationAsync(conversationId, failure, HttpContext.RequestAborted);
            return Ok(failure.Result<object>(English));
        }

        Response.Headers.CacheControl = "no-store";
        await HttpContext.RequestServices.GetRequiredService<AiChatService>().StreamAsync(HttpContext, lease, English);
        return new EmptyResult();
    }

    private AiConversation ReadIdle(Guid conversation)
    {
        var view = Conversations.Read(UserProfile, conversation);
        if (view.Generating) throw new AiFailure("A0400", "aiActionController.message");
        return view;
    }

    private Task<ApiResult<object>> ActionResultAsync(string id, Func<Guid, Task<AiActionView>> action, CancellationToken ct) =>
        ApiQuery.TryId(id, out var actionId) ? ExecuteAsync(null, async () => await action(actionId), ct)
            : Task.FromResult(ApiResult<object>.InvalidFormat(Request));

    private async Task<ApiResult<object>> ExecuteAsync(Guid? conversation, Func<Task<object?>> action, CancellationToken ct)
    {
        try { return ApiResult<object>.Success(await action()); }
        catch (AiActionRejected error) { return error.Error.ToResult(); }
        catch (AiFailure failure)
        {
            if (conversation is { } id) await CloseChangedConversationAsync(id, failure, ct);
            return failure.Result<object>(English);
        }
    }

    private async Task CloseChangedConversationAsync(Guid id, AiFailure failure, CancellationToken ct)
    {
        if (failure.Message == "aiConversations.message") await Actions.CloseAsync(UserProfile.Id, id, English, ct);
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
