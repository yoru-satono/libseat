using Npgsql;

namespace LibSeat.Api;

internal sealed record KnowledgeCitation(int Number, string SourceId, string SectionId, string Title, string Heading,
    string Version, string Excerpt, string Url, double Score);
internal sealed record KnowledgeEvidence(string Status, string? IndexVersion, IReadOnlyList<KnowledgeCitation> Sources)
{
    internal static readonly KnowledgeEvidence Unavailable = new("unavailable", null, []);
}
internal sealed record KnowledgeSection(string SourceId, string SectionId, string Title, string Heading, string Version, string Body);
internal sealed record KnowledgeGeneration(Guid Id, string Fingerprint, string Manifest);

internal sealed class KnowledgeStore(NpgsqlDataSource database, KnowledgeEmbedding embedding, double threshold)
{
    internal async Task<KnowledgeEvidence> SearchAsync(string question, bool administrator, bool english, CancellationToken ct)
    {
        KnowledgeGeneration? generation;
        await using (var connection = await database.OpenConnectionAsync(ct))
            generation = await ActiveAsync(connection, null, ct);
        if (generation is null || generation.Fingerprint != await embedding.FingerprintAsync(ct))
            return KnowledgeEvidence.Unavailable;

        var vector = await embedding.VectorAsync(question, document: false, ct);
        await using var query = database.CreateCommand("""
            WITH eligible AS MATERIALIZED (
                SELECT s.source_id, s.section_id, s.title, s.heading, s.version, v.content, v.embedding
                FROM kb_vectors v JOIN kb_sections s
                  ON s.generation = @generation AND s.source_id = v.metadata->>'sourceId'
                 AND s.section_id = v.metadata->>'sectionId' AND s.version = v.metadata->>'version'
                WHERE v.metadata->>'generation' = @generation::text AND v.metadata->>'scope' = 'GLOBAL'
                  AND (@admin OR s.audience = 'USER')
                  AND (@english = starts_with(s.source_id, 'en-'))
            ), ranked AS (
                SELECT *, embedding <=> @vector::vector AS distance FROM eligible
            )
            SELECT source_id, section_id, title, heading, version, content, 1.0 - distance
            FROM ranked WHERE distance <= 1.0 - @threshold
            ORDER BY distance, source_id, section_id, content LIMIT 20
            """);
        Bind(query, ("generation", generation.Id), ("admin", administrator), ("english", english),
            ("vector", vector), ("threshold", threshold));
        await using var reader = await query.ExecuteReaderAsync(ct);
        var seen = new HashSet<(string, string)>();
        var sources = new List<KnowledgeCitation>();
        while (sources.Count < 5 && await reader.ReadAsync(ct))
        {
            var source = reader.GetString(0);
            var section = reader.GetString(1);
            if (!seen.Add((source, section))) continue;
            var version = reader.GetString(4);
            var url = $"/ai/knowledge/{Uri.EscapeDataString(source)}/{Uri.EscapeDataString(section)}?version={Uri.EscapeDataString(version)}";
            sources.Add(new(sources.Count + 1, source, section, reader.GetString(2), reader.GetString(3),
                version, reader.GetString(5), url, reader.GetDouble(6)));
        }
        return new(sources.Count == 0 ? "empty" : "available", generation.Id.ToString(), sources);
    }

    internal async Task<KnowledgeSection?> SectionAsync(string source, string section, string version,
        bool administrator, CancellationToken ct)
    {
        await using var query = database.CreateCommand("""
            SELECT s.title, s.heading, s.body FROM kb_sections s JOIN kb_state state ON state.active_id = s.generation
            WHERE state.id = 1 AND s.source_id = @source AND s.section_id = @section AND s.version = @version
              AND (@admin OR s.audience = 'USER')
            """);
        Bind(query, ("source", source), ("section", section), ("version", version), ("admin", administrator));
        await using var reader = await query.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct)
            ? new(source, section, reader.GetString(0), reader.GetString(1), version, reader.GetString(2))
            : null;
    }

    internal static async Task<KnowledgeGeneration?> ActiveAsync(NpgsqlConnection connection,
        NpgsqlTransaction? transaction, CancellationToken ct)
    {
        await using var query = new NpgsqlCommand("""
            SELECT g.id, g.fingerprint, g.manifest_hash
            FROM kb_state s JOIN kb_generations g ON g.id = s.active_id WHERE s.id = 1
            """, connection, transaction);
        await using var reader = await query.ExecuteReaderAsync(ct);
        return await reader.ReadAsync(ct) ? new(reader.GetGuid(0), reader.GetString(1), reader.GetString(2)) : null;
    }

    internal static void Bind(NpgsqlCommand query, params (string Name, object Value)[] parameters)
    {
        foreach (var (name, value) in parameters) query.Parameters.AddWithValue(name, value);
    }
}
