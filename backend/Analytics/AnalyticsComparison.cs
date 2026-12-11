namespace LibSeat.Api;

public sealed record AnalyticsChange(decimal? Delta, decimal? PercentagePoints, decimal? RelativeChange, string? ReasonCode);
public sealed record AnalyticsRankingItem(int Rank, Guid LibraryId, string LibraryName, decimal Value, long? Numerator,
    long? Denominator, bool SmallSample, decimal? PreviousValue, AnalyticsChange? Change);
public sealed record AnalyticsComparison(AnalyticsMetadata Metadata, AnalyticsFilter Filter, AnalyticsPeriod Current,
    AnalyticsPeriod? Previous, bool Comparable, string? ComparisonReason, IReadOnlyDictionary<string, AnalyticsChange?> Changes,
    IReadOnlyList<AnalyticsRankingItem> Ranking, int ExcludedLibraries, int TotalLibraries);

internal enum AnalyticsMetric
{
    ROOT_RESERVATIONS, CHECKIN_RATE, NO_SHOW_RATE, USAGE_MINUTES, WAITLIST_CONVERSION_RATE,
    CHECKED_IN_USERS, USAGE_MINUTES_PER_CHECKED_IN_USER, ROOT_CANCELLATION_RATE
}

internal sealed record AnalyticsComparisonQuery(DateOnly? PreviousFrom, DateOnly? PreviousTo, AnalyticsMetric Metric,
    bool RankLibraries, bool Descending, bool Compare, bool ExcludeSmallSamples);

internal readonly record struct AnalyticsMetricValue(decimal? Value, long? Numerator = null, long? Denominator = null)
{
    internal bool IsSmall(int threshold) => Denominator is > 0 && Denominator < threshold;

    internal static AnalyticsMetricValue Read(AnalyticsMetrics metrics, AnalyticsMetric metric) => metric switch
    {
        AnalyticsMetric.ROOT_RESERVATIONS => new(metrics.RootReservationCount),
        AnalyticsMetric.CHECKIN_RATE => new(metrics.CheckinRate, metrics.CheckinNumerator, metrics.CheckinDenominator),
        AnalyticsMetric.NO_SHOW_RATE => new(metrics.NoShowRate, metrics.NoShowNumerator, metrics.NoShowDenominator),
        AnalyticsMetric.USAGE_MINUTES => new(metrics.UsageMinutes),
        AnalyticsMetric.WAITLIST_CONVERSION_RATE => new(metrics.WaitlistConversionRate, metrics.WaitlistNumerator, metrics.WaitlistDenominator),
        AnalyticsMetric.CHECKED_IN_USERS => new(metrics.CheckedInUserCount),
        AnalyticsMetric.USAGE_MINUTES_PER_CHECKED_IN_USER => new(metrics.UsageMinutesPerCheckedInUser, null, metrics.CheckedInUserCount),
        AnalyticsMetric.ROOT_CANCELLATION_RATE => new(metrics.RootCancellationRate, metrics.RootCancellationNumerator, metrics.RootCancellationDenominator),
        _ => throw new ArgumentOutOfRangeException(nameof(metric))
    };

    internal static AnalyticsChange Change(AnalyticsMetricValue current, AnalyticsMetricValue previous)
    {
        if (current.Value is not { } value || previous.Value is not { } baseline)
            return new(null, null, null, "ZERO_DENOMINATOR");
        var delta = value - baseline;
        return new(delta, current.Numerator is not null ? delta * 100 : null,
            baseline == 0 ? null : Math.Round(delta / baseline, 8, MidpointRounding.AwayFromZero),
            baseline == 0 ? "ZERO_BASELINE" : null);
    }
}

public sealed partial class AnalyticsService
{
    internal Task<ApiResult<AnalyticsComparison>> CompareAsync(Guid adminId, AnalyticsQuery query,
        AnalyticsComparisonQuery options, bool english, CancellationToken ct) =>
        ReadAsync(adminId, "compare", english, async (transaction, token) =>
        {
            var scope = await ReadScopeAsync(transaction, query, token);
            var previous = PreviousQuery(query, options, scope.Today);
            var projection = await ReadProjectionAsync(transaction, query, previous, scope.AsOf, false, token);
            var current = projection.Period(query, scope.Today);
            var old = previous is null ? null : projection.Period(previous, scope.Today);
            var comparable = current.PeriodStatus == "COMPLETE" && (old is null || old.PeriodStatus == "COMPLETE");
            var changes = Enum.GetValues<AnalyticsMetric>().ToDictionary(metric => metric.ToString(),
                metric => comparable && old is not null ? AnalyticsMetricValue.Change(AnalyticsMetricValue.Read(current.Summary, metric),
                    AnalyticsMetricValue.Read(old.Summary, metric)) : null);

            IReadOnlyList<AnalyticsRankingItem> ranking = [];
            var excluded = 0;
            var total = 0;
            if (options.RankLibraries && (previous is null || comparable))
            {
                var eligible = await ReadEligibleLibrariesAsync(transaction, scope.Libraries, query, token);
                (ranking, excluded) = Rank(projection, query, previous, eligible, options, smallSampleThreshold);
                total = eligible.Count;
            }
            return new AnalyticsComparison(Metadata(scope.AsOf), scope.Filter, current, old, comparable,
                comparable ? null : "PERIOD_IN_PROGRESS", changes, ranking, excluded, total);
        }, ct);

    private static AnalyticsQuery? PreviousQuery(AnalyticsQuery query, AnalyticsComparisonQuery options, DateOnly today)
    {
        if (!options.Compare) return null;
        var span = query.To.DayNumber - query.From.DayNumber;
        if (options.PreviousFrom.HasValue != options.PreviousTo.HasValue ||
            (options.PreviousFrom is null && query.From.DayNumber <= span))
            throw new AnalyticsFailure("A0400", "ANALYTICS_INVALID_QUERY");
        var from = options.PreviousFrom ?? query.From.AddDays(-span - 1);
        var to = options.PreviousTo ?? query.From.AddDays(-1);
        if (to.DayNumber - from.DayNumber != span)
            throw new AnalyticsFailure("A0400", "ANALYTICS_INVALID_QUERY");
        var previous = query with { From = from, To = to };
        Validate(previous, today);
        return previous;
    }

    private static (IReadOnlyList<AnalyticsRankingItem> Items, int Excluded) Rank(AnalyticsProjection projection,
        AnalyticsQuery query, AnalyticsQuery? previous, IReadOnlyList<AnalyticsLibrary> eligible,
        AnalyticsComparisonQuery options, int threshold)
    {
        var entries = new List<AnalyticsRankingItem>();
        foreach (var library in eligible)
        {
            var metric = AnalyticsMetricValue.Read(projection.LibrarySummary(query, library.Id), options.Metric);
            var small = metric.IsSmall(threshold);
            if (metric.Value is not { } value || (options.ExcludeSmallSamples && small)) continue;
            var past = previous is null ? (AnalyticsMetricValue?)null :
                AnalyticsMetricValue.Read(projection.LibrarySummary(previous, library.Id), options.Metric);
            entries.Add(new(0, library.Id, library.Name, value, metric.Numerator, metric.Denominator,
                small, past?.Value, past is { } baseline ? AnalyticsMetricValue.Change(metric, baseline) : null));
        }

        var ordered = options.Descending ? entries.OrderByDescending(item => item.Value) : entries.OrderBy(item => item.Value);
        var items = ordered.ThenBy(item => item.LibraryName, StringComparer.Ordinal)
            .ThenBy(item => item.LibraryId).Take(10).ToArray();
        var rank = 0;
        for (var index = 0; index < items.Length; index++)
        {
            if (index == 0 || items[index].Value != items[index - 1].Value) rank = index + 1;
            items[index] = items[index] with { Rank = rank };
        }
        return (items, eligible.Count - entries.Count);
    }
}
