using System.Security.Claims;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.IdentityModel.Tokens;

namespace LibSeat.Api;

internal static class JwtAuthentication
{
    private static readonly object AccountKey = new();
    private static readonly object ErrorKey = new();

    internal static void AddLibSeatAuthentication(this IServiceCollection services, IConfiguration configuration)
    {
        var tokens = new JwtTokens(configuration);
        services.AddSingleton(tokens);
        services.AddScoped<AuthAccounts>();
        services.AddAuthentication(JwtBearerDefaults.AuthenticationScheme).AddJwtBearer(options =>
        {
            options.MapInboundClaims = false;
            options.TokenValidationParameters = tokens.ValidationParameters();
            options.Events = new JwtBearerEvents
            {
                OnTokenValidated = ValidateAccountAsync,
                OnAuthenticationFailed = context =>
                {
                    context.HttpContext.Items[ErrorKey] = context.Exception is SecurityTokenExpiredException
                        ? "A0201" : "A0202";
                    return Task.CompletedTask;
                },
                OnChallenge = context =>
                {
                    context.HandleResponse();
                    return WriteErrorAsync(context.HttpContext, context.HttpContext.Items[ErrorKey] as string ?? "A0100");
                },
                OnForbidden = context => WriteErrorAsync(context.HttpContext, "A0301")
            };
        });
        services.AddAuthorization();
    }

    internal static UserProfileResponse CurrentProfile(HttpContext context) =>
        (UserProfileResponse)context.Items[AccountKey]!;

    private static async Task ValidateAccountAsync(TokenValidatedContext context)
    {
        var identity = (ClaimsIdentity)context.Principal!.Identity!;
        if (identity.HasClaim(claim => claim.Type == "tokenType") || JwtTokens.UserId(identity) is not { } id)
        {
            Fail(context, "A0202");
            return;
        }

        var accounts = context.HttpContext.RequestServices.GetRequiredService<AuthAccounts>();
        var account = await accounts.FindAsync(id, context.HttpContext.RequestAborted);
        if (context.Request.Path.StartsWithSegments("/api/v1/admin/ai") &&
            (account?.Profile.Role != "ADMIN" || account.LoginError(DateTimeOffset.UtcNow) is not null))
            context.HttpContext.RequestServices.GetRequiredService<AiConversations>().InvalidateAnalytics(id);
        if (account is null)
        {
            Fail(context, "A0100");
            return;
        }

        if (account.LoginError(DateTimeOffset.UtcNow) is { } error)
        {
            Fail(context, error);
            return;
        }

        var currentIdentity = new ClaimsIdentity(
            [new Claim(ClaimTypes.NameIdentifier, id.ToString()), new Claim(ClaimTypes.Role, account.Profile.Role)],
            JwtBearerDefaults.AuthenticationScheme);
        context.Principal = new ClaimsPrincipal(currentIdentity);
        context.HttpContext.Items[AccountKey] = account.Profile;
    }

    private static void Fail(TokenValidatedContext context, string code)
    {
        context.HttpContext.Items[ErrorKey] = code;
        context.Fail(code);
    }

    private static Task WriteErrorAsync(HttpContext context, string code)
    {
        context.Response.StatusCode = StatusCodes.Status200OK;
        return context.Response.WriteAsJsonAsync(ApiResult<object>.AuthFailure(code, context.Request), context.RequestAborted);
    }
}
