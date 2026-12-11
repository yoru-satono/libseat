
namespace LibSeat.Api;

internal sealed record AnalyticsWeeklyEvidence(Guid ReportId, AnalyticsMetadata Metadata, AnalyticsFilter Filter,
    AnalyticsPeriod Current, AnalyticsPeriod Previous, bool Comparable, string? ComparisonReason,
    IReadOnlyDictionary<string, AnalyticsChange?> Changes, IReadOnlyList<AnalyticsRankingItem> Ranking,
    int ExcludedLibraries, int TotalLibraries, int SmallSampleThreshold, IReadOnlyList<AnalyticsTrend> CurrentTrends,
    IReadOnlyList<AnalyticsTrend> PreviousTrends, AnalyticsWaitlistProcess CurrentWaitlist,
    AnalyticsWaitlistProcess PreviousWaitlist, DateTimeOffset QueriedAt);

public sealed partial class AnalyticsService
{
    internal Task<ApiResult<AnalyticsWeeklyEvidence>> WeeklyEvidenceAsync(Guid admin, Guid report, AiReportQuery input,
        bool english, CancellationToken ct) =>
        ReadAsync(admin, "reportV2", english, async (transaction, token) =>
        {
            var monday = input.WeekStart;
            var query = new AnalyticsQuery(monday, monday.AddDays(6), input.LibraryId, input.Floor, input.Area);
            var past = query with { From = monday.AddDays(-7), To = monday.AddDays(-1) };
            var scope = await ReadScopeAsync(transaction, query, token);
            var projection = await ReadProjectionAsync(transaction, query, past, scope.AsOf, false, token);
            var current = projection.Period(query, scope.Today);
            var previous = projection.Period(past, scope.Today);
            var comparable = current.PeriodStatus == "COMPLETE" && previous.PeriodStatus == "COMPLETE";
            var changes = Enum.GetValues<AnalyticsMetric>().ToDictionary(metric => metric.ToString(),
                metric => comparable ? AnalyticsMetricValue.Change(AnalyticsMetricValue.Read(current.Summary, metric),
                    AnalyticsMetricValue.Read(previous.Summary, metric)) : null);
            var metadata = Metadata(scope.AsOf);
            var currentProcess = await ReadWaitlistProcessAsync(transaction, query, scope, metadata, token);
            var previousProcess = await ReadWaitlistProcessAsync(transaction, past, scope, metadata, token);
            metadata = Metadata(scope.AsOf);
            return new AnalyticsWeeklyEvidence(report, metadata, scope.Filter, current, previous, comparable,
                comparable ? null : "PERIOD_IN_PROGRESS", changes, [], 0, 0, smallSampleThreshold,
                Trends(current), Trends(previous), currentProcess with { Metadata = metadata },
                previousProcess with { Metadata = metadata }, metadata.QueriedAt);

            AnalyticsTrend[] Trends(AnalyticsPeriod period) => Enum.GetValues<AnalyticsMetric>()
                .Select(metric => AnalyticsTrends.Compute(metadata, scope.Filter, period, metric, smallSampleThreshold, english)).ToArray();
        }, ct);
}
