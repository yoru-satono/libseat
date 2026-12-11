using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Authorize]
[Route("api/v1/users/me")]
public sealed class CurrentUserController(AccountWorkflow workflow) : ControllerBase
{
    [HttpGet]
    public ApiResult<UserProfileResponse> Get() =>
        ApiResult<UserProfileResponse>.Success(JwtAuthentication.CurrentProfile(HttpContext));

    [HttpPatch]
    public Task<ApiResult<UserProfileResponse>> Update(UpdateProfileRequest request, CancellationToken cancellationToken)
    {
        var validation = new RequestValidation(English);
        validation.Email(request.Email);
        validation.Size("email", request.Email, 100);
        validation.Size("phone", request.Phone, 20);
        validation.Locale(request.PreferredLocale);
        validation.Password("newPassword", request.NewPassword);
        return validation.Result<UserProfileResponse>() is { } error
            ? Task.FromResult(error)
            : workflow.UpdateProfileAsync(UserId, request, English, cancellationToken);
    }

    [HttpPost("change-requests")]
    public Task<ApiResult<ChangeRequestResponse>> CreateRequest(CreateChangeRequest request, CancellationToken cancellationToken)
    {
        var validation = new RequestValidation(English);
        validation.Required("fieldName", request.FieldName);
        validation.Size("fieldName", request.FieldName, 50);
        validation.Required("newValue", request.NewValue);
        validation.Size("newValue", request.NewValue, 255);
        return validation.Result<ChangeRequestResponse>() is { } error
            ? Task.FromResult(error)
            : workflow.CreateChangeRequestAsync(UserId, request.FieldName!, request.NewValue!, English, cancellationToken);
    }

    [HttpGet("change-requests")]
    public Task<ApiResult<PageResult<ChangeRequestResponse>>> ListRequests([FromQuery] int? page, [FromQuery] int? pageSize,
        CancellationToken cancellationToken)
    {
        var number = page ?? 1;
        var size = pageSize ?? 20;
        if (number < 1 || size is < 1 or > 100)
            return Task.FromResult(ApiResult<PageResult<ChangeRequestResponse>>.Failure("A0400", "page >= 1, 1 <= pageSize <= 100"));
        return workflow.ListChangeRequestsAsync(UserId, number, size, cancellationToken);
    }

    private Guid UserId => JwtAuthentication.CurrentProfile(HttpContext).Id;
    private bool English => ApiLanguage.PreferEnglish(Request);
}
