using LibSeat.Api;

internal static class AnalyticsTrendChecks
{
    internal static void Verify(AnalyticsTrend seed, Action<bool, string> check)
    {
        var first = new DateOnly(2026, 11, 1);
        var values = new[] { 1, 2, 3, 3, 2, 1, 0, 3 };
        var days = values.Select((value, index) => new AnalyticsDay(first.AddDays(index), "COMPLETE", "HAS_RECORDS",
            seed.Period.Summary with { RootReservationCount = value })).ToArray();
        var period = seed.Period with { DateFrom = first, DateTo = days[^1].BusinessDate, Daily = days };
        AnalyticsTrend Trend(AnalyticsMetric metric, bool english = true) =>
            AnalyticsTrends.Compute(seed.Metadata, seed.Filter, period, metric, 20, english);
        var facts = Trend(AnalyticsMetric.ROOT_RESERVATIONS).Facts.ToDictionary(fact => fact.Type);
        check(facts["MAXIMUM"].Dates.SequenceEqual(new[] { first.AddDays(2), first.AddDays(3), first.AddDays(7) }),
            "trend retains all tied maxima");
        check(facts["LONGEST_RISE"].Spans.Single().PointCount == 3 &&
            facts["LONGEST_FALL"].Spans.Single().PointCount == 4 && facts["MAX_FALL"].Spans.Count == 3,
            "strict runs stop at flat or reversing observations");
        check(facts["MAX_RISE"].Spans.Single().ReasonCode == "ZERO_BASELINE" &&
            facts["MAX_RISE"].Spans.Single().RelativeChange is null, "trend zero baseline");
        var ratios = Enumerable.Range(0, 5).Select(index =>
        {
            var metrics = seed.Period.Summary with
            {
                CheckinRate = index == 2 ? null : index / 4m, CheckinNumerator = index == 2 ? 0 : index,
                CheckinDenominator = index == 2 ? 0 : 4
            };
            return new AnalyticsDay(first.AddDays(index), "COMPLETE", "HAS_RECORDS", metrics);
        }).ToArray();
        period = period with { DateTo = ratios[^1].BusinessDate, Daily = ratios };
        var gap = Trend(AnalyticsMetric.CHECKIN_RATE, english: false);
        var rise = gap.Facts.Single(fact => fact.Type == "MAX_RISE");
        check(gap.ValidSampleCount == 4 && gap.Facts.All(fact => !fact.Type.StartsWith("LONGEST", StringComparison.Ordinal)) &&
            rise.Value == 25 && rise.Samples.All(sample => sample.SmallSample) &&
            rise.Text.StartsWith("最大单日上升: 25 个百分点", StringComparison.Ordinal), "zero denominators break trends and changes use points");

        period = period with { Daily = ratios.Select(day => day with { DataStatus = "EMPTY" }).ToArray() };
        var empty = Trend(AnalyticsMetric.ROOT_RESERVATIONS);
        check(empty.Facts.Count == 0 && empty.ReasonCodes.SequenceEqual(new[] { "NO_BUSINESS_RECORDS" }), "empty periods do not produce facts");
    }
}
