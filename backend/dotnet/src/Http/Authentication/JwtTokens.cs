using System.Security.Claims;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Tokens;

namespace LibSeat.Api;

public sealed record TokenPairResponse(string AccessToken, string RefreshToken, int ExpiresIn);

public sealed class JwtTokens
{
    private readonly SigningCredentials signingCredentials;
    private readonly int accessSeconds;
    private readonly int refreshSeconds;
    private readonly JsonWebTokenHandler tokenHandler = new() { SetDefaultTimesOnTokenCreation = false };

    public JwtTokens(IConfiguration configuration)
    {
        var configuredSecret = configuration["Jwt:Secret"]
            ?? throw new InvalidOperationException("Set Jwt__Secret to a base64-encoded signing key of at least 32 bytes.");
        var secret = Convert.FromBase64String(configuredSecret);
        if (secret.Length < 32)
        {
            throw new InvalidOperationException("Jwt__Secret must decode to at least 32 bytes.");
        }

        signingCredentials = new SigningCredentials(new SymmetricSecurityKey(secret), SecurityAlgorithms.HmacSha256);
        accessSeconds = configuration.GetValue("Jwt:AccessTokenExpirationSeconds", 7200);
        refreshSeconds = configuration.GetValue("Jwt:RefreshTokenExpirationSeconds", 604800);
        if (accessSeconds <= 0 || refreshSeconds <= 0)
        {
            throw new InvalidOperationException("JWT lifetimes must be positive seconds.");
        }
    }

    internal TokenValidationParameters ValidationParameters() => new()
    {
        IssuerSigningKey = signingCredentials.Key,
        ValidateIssuerSigningKey = true,
        ValidAlgorithms = [SecurityAlgorithms.HmacSha256],
        ValidateLifetime = true,
        RequireExpirationTime = true,
        ClockSkew = TimeSpan.Zero,
        ValidateIssuer = false,
        ValidateAudience = false
    };

    public TokenPairResponse Issue(UserProfileResponse profile)
    {
        var now = DateTime.UtcNow;
        return new TokenPairResponse(
            IssueToken(profile.Id, "role", profile.Role, now, accessSeconds),
            IssueToken(profile.Id, "tokenType", "refresh", now, refreshSeconds), accessSeconds);
    }

    internal static Guid? UserId(ClaimsIdentity identity) =>
        Guid.TryParseExact(identity.FindFirst("sub")?.Value, "D", out var id) ? id : null;

    public async Task<Guid?> ReadRefreshAsync(string token)
    {
        var result = await tokenHandler.ValidateTokenAsync(token, ValidationParameters());
        return result.IsValid && result.ClaimsIdentity.FindFirst("tokenType")?.Value == "refresh"
            ? UserId(result.ClaimsIdentity) : null;
    }

    private string IssueToken(Guid id, string claim, string value, DateTime now, int lifetime) =>
        tokenHandler.CreateToken(new SecurityTokenDescriptor
        {
            Claims = new Dictionary<string, object> { ["sub"] = id.ToString(), [claim] = value },
            IssuedAt = now,
            Expires = now.AddSeconds(lifetime),
            SigningCredentials = signingCredentials
        });
}
