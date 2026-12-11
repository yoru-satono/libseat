using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Authorize]
[Route("api/v1/ai/knowledge")]
public sealed class KnowledgeController : ControllerBase
{
    [HttpGet("sources/{source}/sections/{section}")]
    public async Task<ApiResult<object>> Section(string source, string section, CancellationToken ct)
    {
        var english = ApiLanguage.PreferEnglish(Request);
        if (!Request.Query.TryGetValue("version", out var version)) return ApiResult<object>.InvalidFormat(Request);
        try
        {
            var service = HttpContext.RequestServices.GetRequiredService<KnowledgeService>();
            var role = JwtAuthentication.CurrentProfile(HttpContext).Role;
            return ApiResult<object>.Success(await service.SectionAsync(source, section, version.ToString(), role == "ADMIN", ct));
        }
        catch (AiFailure failure)
        {
            return failure.Result<object>(english);
        }
    }
}
