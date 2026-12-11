using System.Diagnostics;
using System.Diagnostics.Metrics;
using Npgsql;

namespace LibSeat.Api;

internal sealed class KnowledgeService(KnowledgeSettings? settings, HttpClient http, TimeProvider clock,
    ILogger<KnowledgeService> logger) : IAsyncDisposable
{
    private static readonly Meter Meter = new("LibSeat.Ai.Knowledge");
    private static readonly Counter<long> Searches = Meter.CreateCounter<long>("libseat.ai.knowledge.searches");
    private static readonly Histogram<int> Hits = Meter.CreateHistogram<int>("libseat.ai.knowledge.hits");
    private static readonly Histogram<double> Duration = Meter.CreateHistogram<double>("libseat.ai.knowledge.duration", "ms");
    private static readonly Counter<long> Failures = Meter.CreateCounter<long>("libseat.ai.knowledge.failures");
    private readonly NpgsqlDataSource? database = settings is null ? null : NpgsqlDataSource.Create(settings.Connection);

    internal async Task<KnowledgeEvidence> SearchAsync(AiLease lease, bool english, CancellationToken ct)
    {
        if (settings is null) return KnowledgeEvidence.Unavailable;
        var question = string.Join('\n', lease.Prompt.Where(turn => turn.Role == "user").TakeLast(2).Select(turn => turn.Content));
        var search = question[Math.Max(0, question.Length - 1500)..];
        var started = Stopwatch.GetTimestamp();
        var evidence = KnowledgeEvidence.Unavailable;
        using var deadline = new CancellationTokenSource(settings.Timeout, clock);
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(deadline.Token, ct);
        try
        {
            evidence = await Store(settings).SearchAsync(search, lease.Administrator, english, linked.Token);
            return evidence;
        }
        catch (Exception) when (ct.IsCancellationRequested)
        {
            ct.ThrowIfCancellationRequested();
            throw;
        }
        catch (Exception)
        {
            Failures.Add(1, new KeyValuePair<string, object?>("reason", deadline.IsCancellationRequested ? "timeout" : "backend"));
            return evidence;
        }
        finally
        {
            Searches.Add(1, new KeyValuePair<string, object?>("status", evidence.Status));
            Hits.Record(evidence.Sources.Count);
            Duration.Record(Stopwatch.GetElapsedTime(started).TotalMilliseconds);
            logger.LogDebug("Knowledge index {IndexVersion} {Status}, hits {Hits}", evidence.IndexVersion, evidence.Status, evidence.Sources.Count);
        }
    }

    internal async Task<KnowledgeSection> SectionAsync(string source, string section, string version, bool administrator, CancellationToken ct)
    {
        if (settings is null) throw new AiFailure("C0002", "knowledgeService.message");
        using var deadline = new CancellationTokenSource(settings.Timeout, clock);
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(deadline.Token, ct);
        KnowledgeSection? value;
        try
        {
            value = await Store(settings).SectionAsync(source, section, version, administrator, linked.Token);
        }
        catch (Exception) when (!ct.IsCancellationRequested)
        {
            throw new AiFailure("C0002", "knowledgeService.message2");
        }
        return value ?? throw new AiFailure("A0410", "knowledgeStore.message");
    }

    private KnowledgeStore Store(KnowledgeSettings configured) =>
        new(database!, new(http, configured), configured.Threshold);

    public async ValueTask DisposeAsync()
    {
        http.Dispose();
        if (database is not null) await database.DisposeAsync();
    }
}
