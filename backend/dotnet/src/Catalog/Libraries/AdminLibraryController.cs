using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;

namespace LibSeat.Api;

[ApiController]
[Authorize(Roles = "ADMIN")]
[Route("api/v1/admin/libraries")]
public sealed class AdminLibraryController(LibraryCatalog catalog) : ControllerBase
{
    private bool English => ApiLanguage.PreferEnglish(Request);

    [HttpGet]
    public Task<ApiResult<List<LibraryResponse>>> List(CancellationToken ct) => catalog.ListAsync(ct);

    [HttpGet("{id}")]
    public async Task<ApiResult<LibraryResponse>> Get(string id, CancellationToken ct) =>
        ApiQuery.TryId(id, out var libraryId) ? await catalog.GetAsync(libraryId, English, ct) : ApiResult<LibraryResponse>.InvalidFormat(Request);

    [HttpPost]
    public async Task<ApiResult<LibraryResponse>> Create(WriteLibraryRequest request, CancellationToken ct) =>
        Validate(request, create: true) ?? await catalog.SaveAsync(null, request, English, ct);

    [HttpPut("{id}")]
    public async Task<ApiResult<LibraryResponse>> Update(string id, WriteLibraryRequest request, CancellationToken ct)
    {
        if (!ApiQuery.TryId(id, out var libraryId)) return ApiResult<LibraryResponse>.InvalidFormat(Request);
        return Validate(request, create: false) ?? await catalog.SaveAsync(libraryId, request, English, ct);
    }

    [HttpDelete("{id}")]
    public async Task<ApiResult<object>> Delete(string id, CancellationToken ct) =>
        ApiQuery.TryId(id, out var libraryId) ? await catalog.DeleteAsync(libraryId, English, ct) : ApiResult<object>.InvalidFormat(Request);

    private ApiResult<LibraryResponse>? Validate(WriteLibraryRequest request, bool create)
    {
        var validation = new RequestValidation(English);
        if (create) validation.Required("name", request.Name);
        validation.Size("name", request.Name, 100);
        validation.Size("address", request.Address, 255);
        validation.Size("logoUrl", request.LogoUrl, 500);
        return validation.Result<LibraryResponse>() ?? (!create && request.Name is not null && RequestValidation.IsBlank(request.Name)
            ? ApiResult<LibraryResponse>.Failure("A0400", English ? "Library name is required." : "图书馆名称不能为空白")
            : null);
    }
}
