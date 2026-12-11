using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

internal static class DbQuery
{
    internal static void Bind(this NpgsqlCommand command, string name, NpgsqlDbType type, object? value) =>
        command.Parameters.Add(new NpgsqlParameter(name, type) { Value = value ?? DBNull.Value });

    internal static string? ReadNullableText(this NpgsqlDataReader reader, int column) =>
        reader.IsDBNull(column) ? null : reader.GetString(column);

    internal static async Task<ApiResult<PageResult<T>>> ReadPageAsync<T>(this NpgsqlCommand command,
        int page, int size, Func<NpgsqlDataReader, T> read, CancellationToken ct)
    {
        command.Bind("limit", NpgsqlDbType.Integer, size);
        command.Bind("offset", NpgsqlDbType.Bigint, ((long)page - 1) * size);
        await using var reader = await command.ExecuteReaderAsync(ct);
        var items = new List<T>();
        long total = 0;
        while (await reader.ReadAsync(ct))
        {
            total = reader.GetInt64(reader.FieldCount - 1);
            if (!reader.IsDBNull(0)) items.Add(read(reader));
        }
        return ApiResult<PageResult<T>>.Success(new(items, total, page, size, (total + size - 1) / size));
    }
}
