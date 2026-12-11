using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Route("api/v1/auth")]
public sealed class AuthController(AuthAccounts accounts, JwtTokens tokens, AccountWorkflow workflow) : ControllerBase
{
    public sealed record LoginRequest(string? UserNo, string? Password);
    public sealed record RefreshRequest(string? RefreshToken);

    [HttpPost("register")]
    public Task<ApiResult<object>> Register(RegisterAccountRequest request, CancellationToken cancellationToken)
    {
        var validation = new RequestValidation(English);
        validation.Required("userNo", request.UserNo);
        validation.Size("userNo", request.UserNo, 20);
        validation.Required("realName", request.RealName);
        validation.Size("realName", request.RealName, 50);
        validation.Required("password", request.Password);
        validation.Password("password", request.Password);
        validation.Required("email", request.Email);
        validation.Email(request.Email);
        validation.Size("email", request.Email, 100);
        validation.Size("phone", request.Phone, 20);
        validation.Size("department", request.Department, 100);
        return validation.Result<object>() is { } error
            ? Task.FromResult(error)
            : workflow.RegisterAsync(request, English, cancellationToken);
    }

    [HttpPost("activate")]
    public Task<ApiResult<object>> Activate(AccountTokenRequest request, CancellationToken cancellationToken) =>
        Consume(request.Token, EmailTokenType.ACTIVATION, cancellationToken);

    [HttpPost("email/confirm")]
    public Task<ApiResult<object>> ConfirmEmail(AccountTokenRequest request, CancellationToken cancellationToken) =>
        Consume(request.Token, EmailTokenType.EMAIL_CHANGE, cancellationToken);

    [HttpPost("password/reset-request")]
    public Task<ApiResult<object>> RequestPasswordReset(PasswordResetEmailRequest request, CancellationToken cancellationToken)
    {
        var validation = new RequestValidation(English);
        validation.Required("email", request.Email);
        validation.Email(request.Email);
        return validation.Result<object>() is { } error
            ? Task.FromResult(error)
            : workflow.RequestResetAsync(request.Email!, English, cancellationToken);
    }

    [HttpPost("password/reset")]
    public Task<ApiResult<object>> ResetPassword(PasswordResetRequest request, CancellationToken cancellationToken)
    {
        var validation = new RequestValidation(English);
        validation.Required("token", request.Token);
        validation.Required("newPassword", request.NewPassword);
        validation.Password("newPassword", request.NewPassword);
        return validation.Result<object>() is { } error
            ? Task.FromResult(error)
            : workflow.ConsumeAsync(request.Token!, EmailTokenType.PASSWORD_RESET, request.NewPassword, English, cancellationToken);
    }

    private Task<ApiResult<object>> Consume(string? token, EmailTokenType type, CancellationToken cancellationToken) =>
        RequestValidation.IsBlank(token)
            ? Task.FromResult(ApiResult<object>.MissingFields(Request, ["token"]))
            : workflow.ConsumeAsync(token, type, null, English, cancellationToken);

    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpPost("login")]
    public async Task<ApiResult<TokenPairResponse>> Login(LoginRequest request, CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(request.UserNo) || string.IsNullOrWhiteSpace(request.Password))
        {
            var fields = new List<string>(2);
            if (string.IsNullOrWhiteSpace(request.UserNo)) fields.Add("userNo");
            if (string.IsNullOrWhiteSpace(request.Password)) fields.Add("password");
            return ApiResult<TokenPairResponse>.MissingFields(Request, fields);
        }

        var (account, error) = await accounts.LoginAsync(request.UserNo, request.Password, cancellationToken);
        return account is null
            ? ApiResult<TokenPairResponse>.AuthFailure(error!, Request)
            : ApiResult<TokenPairResponse>.Success(tokens.Issue(account.Profile));
    }

    [HttpPost("refresh")]
    public async Task<ApiResult<TokenPairResponse>> Refresh(RefreshRequest request, CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(request.RefreshToken))
        {
            return ApiResult<TokenPairResponse>.MissingFields(Request, ["refreshToken"]);
        }

        var userId = await tokens.ReadRefreshAsync(request.RefreshToken);
        var account = userId is { } id ? await accounts.FindAsync(id, cancellationToken) : null;
        if (account is null)
        {
            return ApiResult<TokenPairResponse>.AuthFailure("A0202", Request);
        }

        return account.LoginError(DateTimeOffset.UtcNow) is { } error
            ? ApiResult<TokenPairResponse>.AuthFailure(error, Request)
            : ApiResult<TokenPairResponse>.Success(tokens.Issue(account.Profile));
    }

    [Authorize]
    [HttpPost("logout")]
    public ApiResult<object> Logout() => ApiResult<object>.Success(null);
}
