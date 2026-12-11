using System.Diagnostics;
using System.Diagnostics.Metrics;
using System.Threading.Channels;
using Npgsql;

namespace LibSeat.Api;

internal sealed record AiReportWork(Guid Owner, Guid Id, AiReportQuery Query, bool English, long Started, IDisposable Permit);

internal sealed class AiReportWorker(AiReportStore store, AiSettings settings, IServiceScopeFactory scopes,
    TimeProvider clock, ILogger<AiReportWorker> logger) : BackgroundService
{
    private static readonly Meter Meter = new("LibSeat.Ai.Reports");
    private static readonly Counter<long> Requests = Meter.CreateCounter<long>("libseat.ai.report.requests");
    private static readonly Histogram<long> Durations = Meter.CreateHistogram<long>("libseat.ai.report.duration", "ms");
    private readonly Channel<AiReportWork> queue = Channel.CreateBounded<AiReportWork>(settings.MaxConcurrent);

    internal bool Enqueue(AiReportWork work) => queue.Writer.TryWrite(work);

    public override async Task StartAsync(CancellationToken ct)
    {
        try { await store.RecoverAsync(ct); }
        catch (PostgresException error) when (error.SqlState is PostgresErrorCodes.UndefinedTable or PostgresErrorCodes.UndefinedColumn)
        {
            logger.LogWarning("AI report storage requires the business schema migrations");
        }
        await base.StartAsync(ct);
    }

    protected override Task ExecuteAsync(CancellationToken stoppingToken) =>
        Task.WhenAll(Enumerable.Range(0, settings.MaxConcurrent).Select(_ => ProcessAsync(stoppingToken)));

    private async Task ProcessAsync(CancellationToken stoppingToken)
    {
        await foreach (var job in queue.Reader.ReadAllAsync(stoppingToken))
        {
            using var permit = job.Permit;
            var remaining = settings.Timeout - Stopwatch.GetElapsedTime(job.Started);
            using var deadline = new CancellationTokenSource(remaining > TimeSpan.Zero ? remaining : TimeSpan.Zero, clock);
            if (remaining <= TimeSpan.Zero) deadline.Cancel();
            using var overall = CancellationTokenSource.CreateLinkedTokenSource(stoppingToken, deadline.Token);
            var ct = overall.Token;
            var outcome = "failed";
            try
            {
                await using var scope = scopes.CreateAsyncScope();
                var analytics = scope.ServiceProvider.GetRequiredService<AnalyticsService>();
                await analytics.RequireAdminAsync(job.Owner, ct);
                var query = new AnalyticsQuery(job.Query.WeekStart, job.Query.WeekStart.AddDays(6),
                    job.Query.LibraryId, job.Query.Floor, job.Query.Area);
                var result = await analytics.WeeklyEvidenceAsync(job.Owner, job.Id, query, job.English, ct);
                if (result.Data is not { } evidence) throw new AnalyticsFailure(result.Code, result.Reason);
                var document = AiReportContent.Build(evidence, job.English);
                await store.SaveDocumentAsync(job.Id, document, ct);
                await analytics.RequireAdminAsync(job.Owner, ct);
                var model = scope.ServiceProvider.GetRequiredService<AiModelClient>();
                var (selection, usage) = await AiReportWriter.SelectAsync(model, document, job.English, ct);
                await store.CompleteAsync(job.Id, job.Owner, selection, usage, Elapsed(job), clock, ct);
                outcome = "succeeded";
            }
            catch (Exception error)
            {
                var (code, key) = error switch
                {
                    _ when stoppingToken.IsCancellationRequested => ("INTERRUPTED", "aiReportService.interrupted"),
                    _ when deadline.IsCancellationRequested => ("TIMEOUT", "aiReportService.message10"),
                    AiReportInvalidOutput => ("INVALID_OUTPUT", "aiReportService.message8"),
                    AnalyticsFailure { Reason: "ANALYTICS_BUSY" } => ("BUSY", "online.error.ANALYTICS_BUSY"),
                    AnalyticsFailure { Reason: "ANALYTICS_TIMEOUT" } => ("TIMEOUT", "aiReportService.message10"),
                    AnalyticsFailure failure when !failure.Code.StartsWith('C') => ("ACCESS_OR_INPUT", "aiReportService.message9"),
                    _ => ("UNAVAILABLE", "aiReportService.message11")
                };
                try
                {
                    using var save = new CancellationTokenSource(TimeSpan.FromSeconds(5));
                    await store.FailAsync(job.Id, code, AiText.Message(job.English, key), Elapsed(job), save.Token);
                }
                catch (Exception writeError)
                {
                    logger.LogWarning("AI report {ReportId} could not save terminal state ({ErrorType})", job.Id, writeError.GetType().Name);
                }
                logger.LogInformation("AI report {ReportId} ended with {FailureCode}", job.Id, code);
            }
            finally
            {
                var tag = new KeyValuePair<string, object?>("outcome", outcome);
                Requests.Add(1, tag);
                Durations.Record(Elapsed(job), tag);
            }
        }
    }

    internal static long Elapsed(AiReportWork job) => (long)Stopwatch.GetElapsedTime(job.Started).TotalMilliseconds;
}
