using System.Globalization;
using System.Text;
using System.Text.Json.Nodes;

namespace LibSeat.Api;

internal static class AiAnalyticsAnswer
{
    private static readonly string[] MetricLabels =
    [
        "aiAnalyticsAnswer.message", "aiAnalyticsAnswer.message2", "aiAnalyticsAnswer.message3",
        "aiAnalyticsAnswer.message4", "aiAnalyticsAnswer.message5", "online.checkedInUsers",
        "online.usagePerUser", "online.cancellationRate"
    ];

    internal static string? Render(IReadOnlyList<AiQueryResult> results, bool english)
    {
        var answers = new List<string>();
        var seen = new HashSet<string>();
        foreach (var result in results)
        {
            var facts = result.Data switch
            {
                AiAnalyticsMetrics metrics => (metrics.Filter, metrics.Metric, Metrics(metrics, english)),
                AnalyticsTrend trend => (trend.Filter, trend.Metric, Trend(trend, english)),
                AnalyticsWaitlistProcess process => (process.Filter, process.Kind, Process(process, english)),
                _ => default
            };
            if (facts.Item1 is not { } scope || facts.Item3 is not { } body) continue;

            var canonical = (JsonObject)System.Text.Json.JsonSerializer.SerializeToNode(result.Data, AiText.Wire)!;
            // The query cutoff is part of the evidence. Delivery time is not.
            canonical.Remove("queriedAt");
            if (canonical["metadata"] is JsonObject metadata) metadata.Remove("queriedAt");
            if (!seen.Add(canonical.ToJsonString())) continue;

            answers.Add($"[{result.Id}] {scope.LibraryName ?? AiText.Message(english, "aiAnalyticsTools.message5")} · " +
                $"{scope.Floor?.ToString(CultureInfo.InvariantCulture) ?? "—"} · {scope.Area ?? "—"} · {facts.Item2}\n{body}");
        }

        var statuses = results.Where(result => result.Data is AiAnalyticsStatus).ToArray();
        if (answers.Count == 0 && statuses.FirstOrDefault()?.Data is AiAnalyticsStatus first)
            return Status(first, english);
        foreach (var result in statuses)
            answers.Add($"[{result.Id}] {Status((AiAnalyticsStatus)result.Data, english)}");

        return answers.Count > 0 ? string.Join("\n\n", answers) : results.Count == 0 ? null : AiText.Message(english, "aiAnalyticsAnswer.message6");
    }

    private static string Metrics(AiAnalyticsMetrics data, bool english)
    {
        string Text(string key) => AiText.Message(english, key);
        var output = new StringBuilder(Text("online.source")).Append(" · ").AppendLine(At(data.Metadata.AsOf))
            .Append(Range(data.Current.DateFrom, data.Current.DateTo, english)).Append(" · ")
            .AppendLine(Text(data.Current.PeriodStatus == "IN_PROGRESS" ? "online.inProgress" : "online.complete"));
        foreach (var metric in Enum.GetValues<AnalyticsMetric>())
        {
            var value = AnalyticsMetricValue.Read(data.Current.Summary, metric);
            var rate = metric.ToString().EndsWith("_RATE", StringComparison.Ordinal);
            output.Append(Text(MetricLabels[(int)metric])).Append(Text("punctuation.colon")).Append(Number(value.Value, rate, english));
            if (metric == AnalyticsMetric.USAGE_MINUTES) output.Append(Text("aiAnalyticsAnswer.message12"));
            if (metric == AnalyticsMetric.ROOT_CANCELLATION_RATE)
                output.Append($" ({Number(value.Numerator, false, english)} / {Number(value.Denominator, false, english)})");
            output.AppendLine();
        }

        if (data.Previous is { } previous)
        {
            output.AppendLine(Range(previous.DateFrom, previous.DateTo, english));
            if (!data.Comparable) output.AppendLine(Text("online.notComparable"));
            else if (data.Change is { } change)
            {
                var rate = data.Metric.EndsWith("_RATE", StringComparison.Ordinal);
                output.Append(Text("aiAnalyticsAnswer.message25")).Append(Number(rate ? change.PercentagePoints : change.Delta, false, english));
                if (rate) output.Append(Text("aiAnalyticsAnswer.message26"));
                output.Append(Text("aiAnalyticsAnswer.message27")).Append(Number(change.RelativeChange, true, english)).Append(Text("punctuation.period"));
                if (change.ReasonCode is not null) output.Append(change.ReasonCode).Append(Text("punctuation.period"));
                output.AppendLine();
            }
        }
        if (data.Ranking.FirstOrDefault() is { } first) output.Append(Text("online.rankingFirst")).AppendLine(first.LibraryName);
        if (data.Current.Quality.Status == "WARN") output.AppendLine(Text("online.qualityWarning"));
        return output.Append(Text("online.factNote")).ToString();
    }

    internal static string Process(AnalyticsWaitlistProcess data, bool english)
    {
        string Text(string key) => AiText.Message(english, "online." + key);
        string Count(decimal? value) => Number(value, false, english);

        var output = new StringBuilder(Text("processTitle")).Append(" · ").Append(Range(data.DateFrom, data.DateTo, english))
            .Append(" · ").AppendLine(At(data.Metadata.AsOf));
        output.AppendLine($"{Text("coverage")}: {Count(data.Coverage.CompleteCount)} / {Count(data.Coverage.IncompleteCount)}")
            .AppendLine($"{Text("collectionStart")}: {(data.Coverage.CollectionStartedAt is { } start ? At(start) : "—")}");
        if (data.PeriodStatus == "IN_PROGRESS") output.AppendLine(Text("inProgress"));
        if (data.Coverage.Status == "INSUFFICIENT") output.AppendLine(Text("insufficient"));
        var c = data.NotifiedConversion;
        output.AppendLine($"{Text("notifiedConversion")}: {Number(c.Rate, true, english)} ({Count(c.Numerator)} / {Count(c.Denominator)})")
            .AppendLine($"{Text("confirmSource")}: {Count(c.Sources.WaitlistConfirm)}; {Text("matchSource")}: {Count(c.Sources.ReservationMatch)}")
            .AppendLine($"{Text("pendingNotified")}: {Count(data.PendingNotifiedCount)}");
        Duration("creationToTermination", data.CreationToTermination);
        Duration("creationToConversion", data.CreationToConversion);
        foreach (var item in data.TerminalReasons)
            output.AppendLine($"{Text(item.Reason)}: {Count(item.Count)}");
        return output.Append(Text("notifiedDefinition")).ToString();

        void Duration(string key, AnalyticsWaitingDuration value) =>
            output.AppendLine($"{Text(key)}: {Count(value.AverageMinutes)} ({Text("samples")}: {Count(value.SampleCount)})");
    }

    private static string Trend(AnalyticsTrend data, bool english)
    {
        string Text(string key) => AiText.Message(english, key);
        var output = new StringBuilder(Text("trend.title")).Append(" · ").Append(data.Metric).Append(" · ")
            .Append(data.DateFrom.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture)).Append(" — ")
            .AppendLine(data.DateTo.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture));
        output.Append(Text("trend.samples")).Append(": ").Append(data.ValidSampleCount).Append(" · ")
            .Append(Text("online.cutoff")).AppendLine(At(data.Metadata.AsOf));
        foreach (var reason in data.ReasonCodes) output.AppendLine(AiText.Message(english, "trend." + reason));
        foreach (var fact in data.Facts) output.Append('[').Append(fact.Id).Append("] ").AppendLine(fact.Text);
        if (data.Quality.Status == "WARN") output.Append(Text("online.qualityWarning"));
        return output.Append(Text("admin.trendNote")).ToString();
    }

    private static string Status(AiAnalyticsStatus status, bool english) =>
        AiText.Message(english, status.Available ? "online.available" : "online.unavailable");

    private static string Range(DateOnly from, DateOnly to, bool english) =>
        from.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) + AiText.Message(english, "aiAnalyticsAnswer.message21") +
        to.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

    private static string At(DateTimeOffset value) => value.UtcDateTime.ToString("O", CultureInfo.InvariantCulture);

    private static string Number(decimal? value, bool percent, bool english) => value is { } number
        ? Math.Round(percent ? number * 100 : number, 2, MidpointRounding.AwayFromZero).ToString("0.##", CultureInfo.InvariantCulture) + (percent ? "%" : "")
        : AiText.Message(english, "aiAnalyticsAnswer.message28");
}
