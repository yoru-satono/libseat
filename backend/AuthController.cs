using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Route("api/v1/auth")]
public sealed class AuthController(AuthAccounts accounts, JwtTokens tokens) : ControllerBase
{
    public sealed record LoginRequest(string? UserNo, string? Password);
    public sealed record RefreshRequest(string? RefreshToken);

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

[ApiController]
[Authorize]
[Route("api/v1/users/me")]
public sealed class CurrentUserController : ControllerBase
{
    [HttpGet]
    public ApiResult<UserProfileResponse> Get() =>
        ApiResult<UserProfileResponse>.Success(JwtAuthentication.CurrentProfile(HttpContext));
}
