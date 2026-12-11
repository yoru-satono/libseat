using System.Text.Json;
using Npgsql;
using static LibSeat.Api.KnowledgeStore;

namespace LibSeat.Api;

internal sealed record KnowledgePublication(string Status, Guid Generation, int Embedded, int Reused, int Sections, int Chunks);

internal sealed class KnowledgePublisher(NpgsqlDataSource database, KnowledgeEmbedding embedding)
{
    internal async Task<KnowledgePublication> PublishAsync(KnowledgeCatalog catalog, bool rebuild, CancellationToken ct)
    {
        var fingerprint = await embedding.FingerprintAsync(ct);
        await using var connection = await database.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        var previous = await ActiveAsync(connection, transaction, ct);
        if (!rebuild && previous is not null && previous.Fingerprint != fingerprint)
            throw new InvalidOperationException("The embedding model or splitter changed. Run rebuild.");

        async Task<int> ChangeAsync(string sql, params (string Name, object Value)[] parameters)
        {
            await using var command = new NpgsqlCommand(sql, connection, transaction);
            Bind(command, parameters);
            return await command.ExecuteNonQueryAsync(ct);
        }

        async Task CheckActiveAsync()
        {
            await using var command = new NpgsqlCommand("SELECT active_id FROM kb_state WHERE id = 1 FOR UPDATE", connection, transaction);
            var current = await command.ExecuteScalarAsync(ct);
            if (current is null || (current as Guid?) != previous?.Id)
                throw new InvalidOperationException("The active index changed concurrently. Retry sync.");
        }

        Task PruneAsync() => ChangeAsync("""
            CREATE TEMP TABLE knowledge_retired ON COMMIT DROP AS
            SELECT id FROM kb_generations WHERE created_at < now() - interval '1 day'
              AND id IS DISTINCT FROM (SELECT active_id FROM kb_state WHERE id = 1);
            DELETE FROM kb_vectors v USING knowledge_retired r WHERE v.metadata->>'generation' = r.id::text;
            DELETE FROM kb_sections s USING knowledge_retired r WHERE s.generation = r.id;
            DELETE FROM kb_generations g USING knowledge_retired r WHERE g.id = r.id;
            """);

        if (!rebuild && previous?.Manifest == catalog.Hash)
        {
            await CheckActiveAsync();
            await PruneAsync();
            await transaction.CommitAsync(ct);
            return new("unchanged", previous.Id, 0, 0, catalog.Chapters.Count, catalog.Chunks.Count);
        }

        var generation = Guid.NewGuid();
        await ChangeAsync("INSERT INTO kb_generations(id,fingerprint,manifest_hash) VALUES (@id,@fingerprint,@manifest)",
            ("id", generation), ("fingerprint", fingerprint), ("manifest", catalog.Hash));
        foreach (var chapter in catalog.Chapters)
        {
            await ChangeAsync("""
                INSERT INTO kb_sections(generation,source_id,section_id,title,heading,version,audience,body)
                VALUES (@generation,@source,@section,@title,@heading,@version,@audience,@body)
                """, ("generation", generation), ("source", chapter.SourceId), ("section", chapter.SectionId),
                ("title", chapter.Title), ("heading", chapter.Heading), ("version", chapter.Version),
                ("audience", chapter.Audience), ("body", chapter.Body));
        }

        var embedded = 0;
        var reused = 0;
        foreach (var chunk in catalog.Chunks)
        {
            var s = chunk.Chapter;
            var metadata = JsonSerializer.Serialize(new
            {
                generation, s.SourceId, s.SectionId, s.Title, s.Heading, s.Version, s.Audience, s.Scope, chunkHash = chunk.Hash
            }, AiText.Wire);
            if (!rebuild && previous is not null && await ChangeAsync("""
                INSERT INTO kb_vectors(content, metadata, embedding)
                SELECT content, @metadata::jsonb, embedding FROM kb_vectors
                WHERE metadata->>'generation' = @previous AND metadata->>'chunkHash' = @hash
                ORDER BY id LIMIT 1
                """, ("metadata", metadata), ("previous", previous.Id.ToString()), ("hash", chunk.Hash)) == 1)
            {
                reused++;
                continue;
            }

            var vector = await embedding.VectorAsync(chunk.Text, document: true, ct);
            await ChangeAsync("INSERT INTO kb_vectors(content, metadata, embedding) VALUES (@content, @metadata::jsonb, @vector::vector)",
                ("content", chunk.Text), ("metadata", metadata), ("vector", vector));
            embedded++;
        }

        if (fingerprint != await embedding.FingerprintAsync(ct))
            throw new InvalidOperationException("The embedding model changed during publication. Retry with a stable model.");
        await CheckActiveAsync();
        await ChangeAsync("UPDATE kb_state SET active_id = @id WHERE id = 1", ("id", generation));
        if (previous is not null)
        {
            // The shared schema has a single timestamp. For inactive rows it marks retirement.
            await ChangeAsync("UPDATE kb_generations SET created_at = clock_timestamp() WHERE id = @id", ("id", previous.Id));
        }
        await PruneAsync();
        await transaction.CommitAsync(ct);
        return new("published", generation, embedded, reused, catalog.Chapters.Count, catalog.Chunks.Count);
    }
}
