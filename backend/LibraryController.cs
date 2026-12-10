using Microsoft.AspNetCore.Mvc;
using Npgsql;

namespace LibSeat.Api;

public sealed record LibraryResponse(Guid Id, string Name, string? Address, string? LogoUrl, DateTimeOffset CreatedAt);

[ApiController]
[Route("api/v1/libraries")]
public sealed class LibraryController(NpgsqlDataSource dataSource) : ControllerBase
{
    [HttpGet]
    public async Task<ApiResult<List<LibraryResponse>>> List(CancellationToken cancellationToken)
    {
        await using var command = dataSource.CreateCommand("SELECT library_id, name, address, logo_url, created_at FROM libraries");
        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        var libraries = new List<LibraryResponse>();
        while (await reader.ReadAsync(cancellationToken))
        {
            libraries.Add(ReadLibrary(reader));
        }

        return ApiResult<List<LibraryResponse>>.Success(libraries);
    }

    [HttpGet("{id}")]
    public async Task<ApiResult<LibraryResponse>> Get([FromRoute] string id, CancellationToken cancellationToken)
    {
        if (id.Length != 36 || !Guid.TryParseExact(id, "D", out var libraryId))
        {
            return ApiResult<LibraryResponse>.InvalidFormat(Request);
        }

        await using var command = dataSource.CreateCommand("""
            SELECT library_id, name, address, logo_url, created_at
            FROM libraries
            WHERE library_id = $1
            """);
        command.Parameters.Add(new NpgsqlParameter<Guid> { TypedValue = libraryId });

        await using var reader = await command.ExecuteReaderAsync(cancellationToken);
        if (!await reader.ReadAsync(cancellationToken))
        {
            var english = ApiLanguage.PreferEnglish(Request);
            return ApiResult<LibraryResponse>.Failure("A0410", english ? "Library not found" : "图书馆不存在");
        }

        return ApiResult<LibraryResponse>.Success(ReadLibrary(reader));
    }

    private static LibraryResponse ReadLibrary(NpgsqlDataReader reader) => new(
            reader.GetGuid(0),
            reader.GetString(1),
            reader.IsDBNull(2) ? null : reader.GetString(2),
            reader.IsDBNull(3) ? null : reader.GetString(3),
            reader.GetFieldValue<DateTimeOffset>(4));
}
