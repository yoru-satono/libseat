using System.Diagnostics;
using Npgsql;

namespace LibSeat.Api;

internal sealed class AiReportService(AiReportStore store, AiReportWorker worker, AiConversations conversations,
    AiSettings settings, AnalyticsConnection analyticsConnection, AnalyticsService analytics, TimeProvider clock)
{
    internal async Task<AiReportView> CreateAsync(Guid owner, AiReportRequest request, bool english, CancellationToken ct)
    {
        var query = Normalize(request);
        await using var connection = await store.OpenAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        await store.LockAdminAsync(transaction, owner, clock.GetUtcNow(), ct);
        if (await store.FindRequestAsync(transaction, owner, query.RequestId, ct) is { } existing)
        {
            if (existing.Query != query) throw new AiFailure("A0400", "aiReportService.message4");
            return existing;
        }
        if (!analyticsConnection.Enabled) throw new AiFailure("C0002", "aiReportService.message5");
        if (!settings.Enabled) throw new AiFailure("C0002", "aiReportService.message6");

        var permit = conversations.AcquireReport(owner);
        var accepted = false;
        try
        {
            var id = Guid.NewGuid();
            var work = new AiReportWork(owner, id, query, english, Stopwatch.GetTimestamp(), permit);
            var view = await store.InsertAsync(transaction, owner, id, query, settings, english ? "en-US" : "zh-CN", ct);
            // Once the row is inserted, complete admission even if the HTTP client leaves.
            await transaction.CommitAsync(CancellationToken.None);
            accepted = worker.Enqueue(work);
            if (accepted) return view;
            await store.FailAsync(id, "UNAVAILABLE", AiText.Message(english, "aiReportService.message7"),
                AiReportWorker.Elapsed(work), CancellationToken.None);
            throw new AiFailure("C0002", "aiReportService.message7");
        }
        catch (PostgresException error) when (error.SqlState == PostgresErrorCodes.UniqueViolation)
        {
            throw new AiFailure("C0002", "aiRequestLimiter.message", "AI_OWNER_BUSY");
        }
        finally { if (!accepted) permit.Dispose(); }
    }

    internal async Task<AiReportView> GetAsync(Guid owner, Guid id, CancellationToken ct)
    {
        await analytics.RequireAdminAsync(owner, ct);
        var result = await store.GetAsync(owner, id, ct);
        await analytics.RequireAdminAsync(owner, ct);
        return result;
    }

    internal async Task<PageResult<AiReportView>> ListAsync(Guid owner, int page, int pageSize, CancellationToken ct)
    {
        await analytics.RequireAdminAsync(owner, ct);
        if (page is < 1 or > 10_000 || pageSize is < 1 or > 50) throw new AiFailure("A0400", "aiReportService.message12");
        var result = await store.ListAsync(owner, page, pageSize, ct);
        await analytics.RequireAdminAsync(owner, ct);
        return result;
    }

    internal async Task DeleteAsync(Guid owner, Guid id, CancellationToken ct)
    {
        await analytics.RequireAdminAsync(owner, ct);
        await store.DeleteAsync(owner, id, ct);
    }

    private AiReportQuery Normalize(AiReportRequest request)
    {
        if (request.RequestId is not { } id) throw new AiFailure("A0400", "aiReportService.message2");
        var today = DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(clock.GetUtcNow(), AiText.Zone).DateTime);
        var monday = request.WeekStart ?? today.AddDays(-((int)today.DayOfWeek + 6) % 7 - 7);
        if (monday.DayOfWeek != DayOfWeek.Monday || monday.DayNumber < 7 || monday.DayNumber > today.DayNumber - 7)
            throw new AiFailure("A0400", "aiReportService.message3");
        var area = string.IsNullOrWhiteSpace(request.Area) ? null : request.Area.Trim();
        if (area is not (null or "QUIET" or "DISCUSSION" or "COMPUTER") || request.Floor is < short.MinValue or > short.MaxValue)
            throw new AnalyticsFailure("A0400", "ANALYTICS_INVALID_QUERY");
        return new(id, monday, request.LibraryId, request.Floor, area);
    }
}
