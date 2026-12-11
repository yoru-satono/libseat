using Microsoft.AspNetCore.Mvc;
using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed record LibraryResponse(Guid Id, string Name, string? Address, string? LogoUrl, DateTimeOffset CreatedAt);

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

public sealed record WriteLibraryRequest(string? Name, string? Address, string? LogoUrl);

public sealed class LibraryCatalog(NpgsqlDataSource dataSource)
{
    private const string Columns = "library_id, name, address, logo_url, created_at";

    internal async Task<ApiResult<List<LibraryResponse>>> ListAsync(CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"SELECT {Columns} FROM libraries");
        await using var reader = await command.ExecuteReaderAsync(ct);
        var libraries = new List<LibraryResponse>();
        while (await reader.ReadAsync(ct)) libraries.Add(ReadLibrary(reader));
        return ApiResult<List<LibraryResponse>>.Success(libraries);
    }

    internal async Task<ApiResult<LibraryResponse>> GetAsync(Guid id, bool english, CancellationToken ct)
    {
        await using var command = dataSource.CreateCommand($"SELECT {Columns} FROM libraries WHERE library_id = @id");
        command.Bind("id", NpgsqlDbType.Uuid, id);
        var library = await ReadOneAsync(command, ct);
        return library is null ? NotFound<LibraryResponse>(english) : ApiResult<LibraryResponse>.Success(library);
    }

    internal async Task<ApiResult<LibraryResponse>> SaveAsync(Guid? id, WriteLibraryRequest request, bool english, CancellationToken ct)
    {
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        if (request.Name is not null)
        {
            // The shared schema allows duplicate names, so hold the name check through the write.
            await using var gate = new NpgsqlCommand("SELECT pg_advisory_xact_lock(hashtext('libseat.library-names'), 0)", connection, transaction);
            await gate.ExecuteNonQueryAsync(ct);
        }

        LibraryResponse? existing = null;
        if (id is { } library)
        {
            await using var lookup = new NpgsqlCommand($"SELECT {Columns} FROM libraries WHERE library_id = @id FOR NO KEY UPDATE", connection, transaction);
            lookup.Bind("id", NpgsqlDbType.Uuid, library);
            existing = await ReadOneAsync(lookup, ct);
            if (existing is null) return NotFound<LibraryResponse>(english);
            if (request is { Name: null, Address: null, LogoUrl: null })
                return ApiResult<LibraryResponse>.Success(existing);
        }

        if (request.Name is not null && request.Name != existing?.Name)
        {
            await using var duplicate = new NpgsqlCommand("SELECT EXISTS (SELECT FROM libraries WHERE name = @name)", connection, transaction);
            duplicate.Bind("name", NpgsqlDbType.Text, request.Name);
            if ((bool)(await duplicate.ExecuteScalarAsync(ct))!)
                return ApiResult<LibraryResponse>.Failure("A0502", english ? "This library name already exists" : "图书馆名称已存在");
        }

        var sql = existing is null
            ? $"INSERT INTO libraries (name, address, logo_url) VALUES (@name, @address, @logo) RETURNING {Columns}"
            : $"""
                UPDATE libraries SET name = COALESCE(@name, name), address = COALESCE(@address, address), logo_url = COALESCE(@logo, logo_url)
                WHERE library_id = @id RETURNING {Columns}
                """;
        await using var write = new NpgsqlCommand(sql, connection, transaction);
        if (existing is not null) write.Bind("id", NpgsqlDbType.Uuid, id);
        write.Bind("name", NpgsqlDbType.Text, request.Name);
        write.Bind("address", NpgsqlDbType.Text, request.Address);
        write.Bind("logo", NpgsqlDbType.Text, request.LogoUrl);
        var saved = await ReadOneAsync(write, ct);
        await transaction.CommitAsync(ct);
        return ApiResult<LibraryResponse>.Success(saved);
    }

    internal async Task<ApiResult<object>> DeleteAsync(Guid id, bool english, CancellationToken ct)
    {
        await using var connection = await dataSource.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        await using var library = new NpgsqlCommand("SELECT library_id FROM libraries WHERE library_id = @id FOR UPDATE", connection, transaction);
        library.Bind("id", NpgsqlDbType.Uuid, id);
        if (await library.ExecuteScalarAsync(ct) is null) return NotFound<object>(english);

        await using (var dependencies = new NpgsqlCommand("""
            SELECT EXISTS (SELECT FROM seats WHERE library_id = @id),
                   EXISTS (SELECT FROM system_rules WHERE library_id = @id)
            """, connection, transaction))
        {
            dependencies.Bind("id", NpgsqlDbType.Uuid, id);
            await using var reader = await dependencies.ExecuteReaderAsync(ct);
            await reader.ReadAsync(ct);
            if (reader.GetBoolean(0))
                return ApiResult<object>.Failure("A0400", english ? "Remove the library’s seats before deleting it." : "该图书馆下仍有座位，无法删除");
            if (reader.GetBoolean(1))
                return ApiResult<object>.Failure("A0400", english ? "Remove the library-specific rules first." : "请先移除图书馆级规则");
        }

        await using var delete = new NpgsqlCommand("DELETE FROM libraries WHERE library_id = @id", connection, transaction);
        delete.Bind("id", NpgsqlDbType.Uuid, id);
        await delete.ExecuteNonQueryAsync(ct);
        await transaction.CommitAsync(ct);
        return ApiResult<object>.Success(null);
    }

    private static ApiResult<T> NotFound<T>(bool english) where T : class =>
        ApiResult<T>.Failure("A0410", english ? "Library not found" : "图书馆不存在");

    private static async Task<LibraryResponse?> ReadOneAsync(NpgsqlCommand command, CancellationToken ct)
    {
        await using var reader = await command.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct) ? ReadLibrary(reader) : null;
    }

    private static LibraryResponse ReadLibrary(NpgsqlDataReader reader) => new(reader.GetGuid(0), reader.GetString(1),
        AuthAccounts.ReadText(reader, 2), AuthAccounts.ReadText(reader, 3), reader.GetFieldValue<DateTimeOffset>(4));
}
