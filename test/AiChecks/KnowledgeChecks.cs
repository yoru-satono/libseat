using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using LibSeat.Api;
using Microsoft.Extensions.Configuration;
using Npgsql;

internal static class KnowledgeChecks
{
    internal static void Catalog()
    {
        // Values produced by KnowledgeCatalog.load() from Java 86ea67f.
        var catalog = KnowledgeCatalog.Load();
        Check(catalog.Chapters.Count == 72 && catalog.Chunks.Count == 84, "corpus shape");
        Check(catalog.Hash == "7d0c1c3f6e805bf38575378a66731e645608ec43c008e33c4628d594e1fd0fcf", "manifest hash");
        var versions = catalog.Chapters.Where(chapter => chapter.SectionId == "booking-time").Select(chapter => chapter.Version);
        Check(versions.SequenceEqual([
            "140d422543a9592a37d835c5d593c87a138ad04baae49db0fef3bc777bd26aab",
            "5ae0d31e534437804b69d5889e2796ce64c2e25cc5c53192b05e38c942cefc0b"
        ]), "Chinese and English source versions");
        Check(catalog.Chunks[0].Hash == "c8c1088f424d0e4b847fd392db73ff5580d2664414ec9f757bff83defeb4b688"
            && catalog.Chunks[^1].Hash == "db092869e1224fd9e2f93bea2d8febcce9e303dc8ac5842ff6a0f0cfe43a94b7", "chunk hashes");
        Console.WriteLine("Java manifest, section versions and chunk hashes match.");
    }

    internal static async Task PublishAsync()
    {
        var config = Configuration();
        var settings = KnowledgeSettings.Load(config, writer: true)!;
        var readerSettings = KnowledgeSettings.Load(config)!;
        if (new NpgsqlConnectionStringBuilder(settings.Connection).Database != "libseat_knowledge_checks")
            throw new InvalidOperationException("Use the dedicated libseat_knowledge_checks database.");
        await using var database = NpgsqlDataSource.Create(settings.Connection);
        await using var readerDb = NpgsqlDataSource.Create(readerSettings.Connection);
        using var handler = new EmbeddingFixture();
        using var http = new HttpClient(handler);
        var geminiSettings = settings with { Provider = "gemini", Model = "gemini-embedding-001", ApiKey = "fixture" };
        var gemini = new KnowledgeEmbedding(http, geminiSettings);
        var publisher = new KnowledgePublisher(database, gemini);
        var store = new KnowledgeStore(readerDb, gemini, 0.45);
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(40));
        var ct = deadline.Token;
        var initial = Sample("Published material.", "Removed section.");
        var first = await publisher.PublishAsync(initial, true, ct);
        Check(first.Embedded == 2 && first.Reused == 0, "initial publication");
        Check((await publisher.PublishAsync(initial, false, ct)).Status == "unchanged", "unchanged sync");
        var updated = await publisher.PublishAsync(Sample("Published material."), false, ct);
        Check(updated.Embedded == 0 && updated.Reused == 1 && updated.Generation != first.Generation, "reuse and removal");
        Check(await store.SectionAsync("en-test-guide", "old", initial.Chapters[1].Version, false, ct) is null,
            "removed chapter and old version");
        Check(await store.SectionAsync("en-test-guide", "current", Sample("Published material.").Chapters[0].Version, false, ct)
            is { Body: "Published material." }, "active chapter");

        var changedModel = new KnowledgePublisher(database, new KnowledgeEmbedding(http, geminiSettings with { Model = "fixture-next" }));
        await FailsAsync<InvalidOperationException>(() => changedModel.PublishAsync(initial, false, ct));
        handler.Fail = true;
        await FailsAsync<HttpRequestException>(() => changedModel.PublishAsync(initial, true, ct));
        handler.Fail = false;
        var known = await store.SearchAsync("Question", false, true, ct);
        Check(known.IndexVersion == updated.Generation.ToString() && known.Status == "available", "failed rebuild preserves active generation");
        var rebuilt = await changedModel.PublishAsync(initial, true, ct);
        Check(rebuilt.Embedded == 2 && rebuilt.Reused == 0, "explicit rebuild");
        Check((await store.SearchAsync("Question", false, true, ct)).Status == "unavailable", "model fingerprint mismatch");

        handler.Rendezvous = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var next = new[] { "Writer one.", "Writer two." }.Select(async body =>
        {
            try { return await changedModel.PublishAsync(Sample(body), false, ct); }
            catch (InvalidOperationException error) when (error.Message.Contains("concurrently", StringComparison.Ordinal)) { return null; }
        });
        var publications = await Task.WhenAll(next);
        Check(publications.Count(publication => publication is not null) == 1, "concurrent publication");
        var winner = publications.OfType<KnowledgePublication>().Single();
        var activeBody = await new KnowledgeStore(readerDb, new KnowledgeEmbedding(http, geminiSettings with { Model = "fixture-next" }), 0.45)
            .SearchAsync("Question", false, true, ct);
        Check(activeBody.IndexVersion == winner.Generation.ToString() && activeBody.Sources.Count == 1, "only winner is searchable");

        await using var age = database.CreateCommand("UPDATE kb_generations SET created_at = now() - interval '2 days' WHERE id = @id");
        age.Parameters.AddWithValue("id", rebuilt.Generation);
        Check(await age.ExecuteNonQueryAsync(ct) == 1, "retired version retained after switch");
        await changedModel.PublishAsync(Sample("Final publication."), false, ct);
        await using var count = database.CreateCommand("""
            SELECT (SELECT count(*) FROM kb_generations WHERE id=@id) +
                   (SELECT count(*) FROM kb_sections WHERE generation=@id) +
                   (SELECT count(*) FROM kb_vectors WHERE metadata->>'generation'=@id::text)
            """);
        count.Parameters.AddWithValue("id", rebuilt.Generation);
        Check(await count.ExecuteScalarAsync(ct) is 0L, "retired generation cleaned");
        await using var rejectWrite = readerDb.CreateCommand("UPDATE kb_state SET active_id = NULL WHERE id = 0");
        await FailsAsync<PostgresException>(() => rejectWrite.ExecuteNonQueryAsync(ct));
        Console.WriteLine("pgvector publication, reuse, rollback, concurrency, retirement and reader access passed.");
    }

    internal static async Task ProbeAsync()
    {
        var settings = KnowledgeSettings.Load(Configuration(), writer: true)!;
        using var http = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false });
        var adapter = new KnowledgeEmbedding(http, settings);
        using var deadline = new CancellationTokenSource(TimeSpan.FromMinutes(2));
        await adapter.FingerprintAsync(deadline.Token);
        var doc = await adapter.VectorAsync("Public example: libraries lend books.", true, deadline.Token);
        var query = await adapter.VectorAsync("Where can I borrow books?", false, deadline.Token);
        foreach (var vector in new[] { doc, query })
        {
            var values = JsonSerializer.Deserialize<float[]>(vector)!;
            Check(values.Length == 1024 && Math.Abs(values.Sum(value => (double)value * value) - 1) < 0.001, "embedding dimension and norm");
        }
        Console.WriteLine($"{settings.Provider} document and query both returned 1024 finite values with unit norm.");
    }

    private static IConfiguration Configuration() => new ConfigurationBuilder().AddEnvironmentVariables().Build();

    private static KnowledgeCatalog Sample(string current, string? removed = null)
    {
        var markdown = $"## current | Current\n{current}";
        if (removed is not null) markdown += $"\n\n## old | Old\n{removed}";
        return KnowledgeCatalog.Create([new("en-test-guide", "Test guide", "USER", "GLOBAL", "test.md")], _ => markdown);
    }

    private static void Check(bool condition, string label)
    {
        if (!condition) throw new InvalidOperationException($"Knowledge check failed: {label}.");
    }

    private static async Task FailsAsync<T>(Func<Task> action) where T : Exception
    {
        try { await action(); }
        catch (T) { return; }
        throw new InvalidOperationException($"Expected {typeof(T).Name}.");
    }

    private sealed class EmbeddingFixture : HttpMessageHandler
    {
        internal bool Fail { get; set; }
        internal TaskCompletionSource? Rendezvous { get; set; }
        private int arrivals;

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            Check(request.RequestUri!.AbsolutePath.EndsWith(":embedContent", StringComparison.Ordinal), "native Gemini path");
            Check(request.Headers.Contains("x-goog-api-key"), "native Gemini credentials");
            var payload = await request.Content!.ReadFromJsonAsync<JsonElement>(cancellationToken: ct);
            var task = payload.GetProperty("taskType").GetString();
            Check(task is "RETRIEVAL_QUERY" or "RETRIEVAL_DOCUMENT" && payload.GetProperty("outputDimensionality").GetInt32() == 1024,
                "native Gemini task and dimensions");
            if (Rendezvous is { } gate && task == "RETRIEVAL_DOCUMENT")
            {
                if (Interlocked.Increment(ref arrivals) == 2) gate.TrySetResult();
                await gate.Task.WaitAsync(ct);
            }
            if (Fail) return new(HttpStatusCode.ServiceUnavailable);
            var values = new float[1024];
            values[0] = 3;
            values[1] = 4;
            return new(HttpStatusCode.OK) { Content = JsonContent.Create(new { embedding = new { values } }) };
        }
    }
}
