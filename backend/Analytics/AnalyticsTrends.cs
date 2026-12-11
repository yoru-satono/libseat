using System.Globalization;

namespace LibSeat.Api;

internal sealed record AnalyticsObservation(DateOnly Date, decimal Value, long? Numerator, long? Denominator, bool SmallSample);
internal sealed record AnalyticsTrendSpan(AnalyticsObservation Start, AnalyticsObservation End, int PointCount, decimal Delta,
    decimal? PercentagePoints, decimal? RelativeChange, string? ReasonCode);
internal sealed record AnalyticsTrendFact(string Id, string Type, decimal Value, IReadOnlyList<DateOnly> Dates,
    IReadOnlyList<AnalyticsTrendSpan> Spans, IReadOnlyList<AnalyticsObservation> Samples, string Text);
internal sealed record AnalyticsTrend(string Kind, string TrendVersion, AnalyticsMetadata Metadata, AnalyticsFilter Filter,
    string Metric, AnalyticsPeriod Period, DateOnly DateFrom, DateOnly DateTo, string PeriodStatus, string DataStatus,
    AnalyticsQuality Quality, int SmallSampleThreshold, int ValidSampleCount, IReadOnlyList<DateOnly> ExcludedDates,
    IReadOnlyList<string> ReasonCodes, IReadOnlyList<AnalyticsTrendFact> Facts);

public sealed partial class AnalyticsService
{
    internal Task<ApiResult<AnalyticsTrend>> TrendsAsync(Guid adminId, AnalyticsQuery query, AnalyticsMetric metric,
        bool english, CancellationToken ct) =>
        ReadAsync(adminId, "trends", english, async (transaction, token) =>
        {
            var scope = await ReadScopeAsync(transaction, query, token);
            var snapshot = await ReadProjectionAsync(transaction, query, null, scope.AsOf, false, token);
            var period = snapshot.Period(query, scope.Today);
            return AnalyticsTrends.Compute(Metadata(scope.AsOf), scope.Filter, period, metric, smallSampleThreshold, english);
        }, ct);
}

internal static class AnalyticsTrends
{
    internal static AnalyticsTrend Compute(AnalyticsMetadata metadata, AnalyticsFilter filter, AnalyticsPeriod period,
        AnalyticsMetric metric, int threshold, bool english)
    {
        var excludedDates = new List<DateOnly>();
        var points = new List<AnalyticsObservation>();
        var hasRecords = false;
        foreach (var day in period.Daily)
        {
            if (day.PeriodStatus == "IN_PROGRESS")
            {
                excludedDates.Add(day.BusinessDate);
                continue;
            }

            hasRecords |= day.DataStatus == "HAS_RECORDS";
            var observation = AnalyticsMetricValue.Read(day.Metrics, metric);
            if (observation.Value is { } value)
                points.Add(new(day.BusinessDate, value, observation.Numerator, observation.Denominator, observation.IsSmall(threshold)));
        }

        var reasons = new List<string>();
        if (excludedDates.Count != 0) reasons.Add("IN_PROGRESS_POINTS_EXCLUDED");
        if (!hasRecords)
        {
            points.Clear();
            reasons.Add("NO_BUSINESS_RECORDS");
        }
        else if (points.Count == 0) reasons.Add("NO_VALID_SAMPLES");

        var facts = points.Count == 0 ? [] : ComputeFacts(points, metric, english);
        return new("TREND", "trend-v1", metadata, filter, metric.ToString(), period, period.DateFrom, period.DateTo,
            period.PeriodStatus, period.DataStatus, period.Quality, threshold, points.Count, excludedDates, reasons, facts);
    }

    private static List<AnalyticsTrendFact> ComputeFacts(List<AnalyticsObservation> points, AnalyticsMetric metric, bool english)
    {
        var rate = metric is AnalyticsMetric.CHECKIN_RATE or AnalyticsMetric.NO_SHOW_RATE or
            AnalyticsMetric.WAITLIST_CONVERSION_RATE or AnalyticsMetric.ROOT_CANCELLATION_RATE;
        var facts = new List<AnalyticsTrendFact>();
        foreach (var (type, value) in new[] { ("MAXIMUM", points.Max(point => point.Value)), ("MINIMUM", points.Min(point => point.Value)) })
        {
            var tied = points.Where(point => point.Value == value).ToArray();
            facts.Add(Fact(type, value, tied.Select(point => point.Date).ToArray(), [], tied, metric, rate ? "%" : "", english));
        }

        var pairs = new List<AnalyticsTrendSpan>();
        var rises = new List<AnalyticsTrendSpan>();
        var falls = new List<AnalyticsTrendSpan>();
        var runStart = 0;
        var sign = 0;
        for (var index = 1; index < points.Count; index++)
        {
            var a = points[index - 1];
            var b = points[index];
            var adjacent = b.Date.DayNumber - a.Date.DayNumber == 1;
            var next = adjacent ? b.Value.CompareTo(a.Value) : 0;
            if (adjacent) pairs.Add(Span(a, b, 2));
            if (next != sign || next == 0)
            {
                AddRun(index - 1);
                runStart = next == 0 ? index : index - 1;
            }
            sign = next;
        }
        AddRun(points.Count - 1);

        foreach (var (type, candidates) in new[]
        {
            ("MAX_RISE", pairs.Where(span => span.Delta > 0).ToArray()),
            ("MAX_FALL", pairs.Where(span => span.Delta < 0).ToArray())
        })
        {
            if (candidates.Length == 0) continue;
            var delta = type == "MAX_RISE" ? candidates.Max(span => span.Delta) : candidates.Min(span => span.Delta);
            var tied = candidates.Where(span => span.Delta == delta).ToArray();
            facts.Add(Fact(type, rate ? delta * 100 : delta, [], tied, Samples(points, tied), metric,
                rate ? (english ? " percentage points" : " 个百分点") : "", english));
        }
        foreach (var (type, candidates) in new[] { ("LONGEST_RISE", rises), ("LONGEST_FALL", falls) })
        {
            if (candidates.Count == 0) continue;
            var length = candidates.Max(span => span.PointCount);
            var tied = candidates.Where(span => span.PointCount == length).ToArray();
            facts.Add(Fact(type, length, [], tied, Samples(points, tied), metric, english ? " days" : " 天", english));
        }
        return facts;

        void AddRun(int end)
        {
            if (sign != 0 && end - runStart >= 2)
                (sign > 0 ? rises : falls).Add(Span(points[runStart], points[end], end - runStart + 1));
        }
    }

    private static AnalyticsTrendSpan Span(AnalyticsObservation a, AnalyticsObservation b, int count)
    {
        var change = AnalyticsMetricValue.Change(new(b.Value, b.Numerator, b.Denominator), new(a.Value, a.Numerator, a.Denominator));
        return new(a, b, count, change.Delta!.Value, change.PercentagePoints, change.RelativeChange, change.ReasonCode);
    }

    private static AnalyticsObservation[] Samples(List<AnalyticsObservation> points, AnalyticsTrendSpan[] spans) =>
        points.Where(point => spans.Any(span => point.Date >= span.Start.Date && point.Date <= span.End.Date)).ToArray();

    private static AnalyticsTrendFact Fact(string type, decimal value, DateOnly[] dates, AnalyticsTrendSpan[] spans,
        AnalyticsObservation[] samples, AnalyticsMetric metric, string unit, bool english)
    {
        var ranges = dates.Length == 0
            ? spans.Take(10).Select(span => $"{Day(span.Start.Date)} — {Day(span.End.Date)}")
            : dates.Take(10).Select(Day);
        var label = type switch
        {
            "MAXIMUM" => english ? "Maximum" : "最高值",
            "MINIMUM" => english ? "Minimum" : "最低值",
            "MAX_RISE" => english ? "Largest daily rise" : "最大单日上升",
            "MAX_FALL" => english ? "Largest daily fall" : "最大单日下降",
            "LONGEST_RISE" => english ? "Longest strict rise" : "最长连续上升",
            "LONGEST_FALL" => english ? "Longest strict fall" : "最长连续下降",
            _ => throw new ArgumentOutOfRangeException(nameof(type))
        };
        var display = Math.Round(unit == "%" ? value * 100 : value, 8, MidpointRounding.AwayFromZero)
            .ToString("0.########", CultureInfo.InvariantCulture);
        var ties = Math.Max(dates.Length, spans.Length);
        var text = $"{label}: {display}{unit} · {string.Join(", ", ranges)} · {(english ? "Ties" : "并列数量")} {ties}";
        if (samples.Any(sample => sample.SmallSample))
            text += english ? " · Small sample: check the denominator" : " · 小样本：请结合分母核对";
        return new($"T_{metric}_{type}", type, value, dates, spans, samples, text);
    }

    private static string Day(DateOnly date) => date.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
}
