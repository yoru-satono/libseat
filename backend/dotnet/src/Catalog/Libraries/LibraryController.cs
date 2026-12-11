using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Route("api/v1/libraries")]
public sealed class LibraryController(LibraryCatalog catalog) : ControllerBase
{
    [HttpGet]
    public Task<ApiResult<List<LibraryResponse>>> List(CancellationToken ct) => catalog.ListAsync(ct);

    [HttpGet("{id}")]
    public async Task<ApiResult<LibraryResponse>> Get(string id, CancellationToken ct) =>
        ApiQuery.TryId(id, out var libraryId)
            ? await catalog.GetAsync(libraryId, ApiLanguage.PreferEnglish(Request), ct)
            : ApiResult<LibraryResponse>.InvalidFormat(Request);
}
