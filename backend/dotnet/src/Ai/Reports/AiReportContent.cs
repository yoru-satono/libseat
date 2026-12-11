using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace LibSeat.Api;

public sealed record AiReportRequest(Guid? RequestId, DateOnly? WeekStart, Guid? LibraryId, int? Floor, string? Area);
internal sealed record AiReportQuery(Guid RequestId, DateOnly WeekStart, Guid? LibraryId, int? Floor, string? Area);
internal sealed record AiReportFact(string Id, string Text);
internal sealed record AiReportMetric(string Metric, string Label, string Current, string Previous,
    string NumeratorDenominator, string PreviousNumeratorDenominator, string Change);
internal sealed record AiReportPoint(string Date, decimal? Value);
internal sealed record AiReportTrend(string Title, string Unit, IReadOnlyList<AiReportPoint> Current, IReadOnlyList<AiReportPoint> Previous);
internal sealed record AiReportDocument(JsonElement Evidence, IReadOnlyList<AiReportMetric> Metrics, IReadOnlyList<AiReportFact> Facts,
    IReadOnlyList<AiReportTrend> Trends, IReadOnlyList<string> AllowedSuggestions);
internal sealed record AiReportSelection(IReadOnlyList<string> SummaryFactIds, IReadOnlyList<string> ChangeFactIds, IReadOnlyList<string> Suggestions);
internal sealed record AiReportView(Guid Id, AiReportQuery Query, string Status, AiReportDocument? Document, AiReportSelection? Selection,
    string Provider, string Model, string PromptVersion, string TemplateVersion, int InputTokens, int OutputTokens, bool UsageKnown,
    long DurationMs, string? FailureCode, string? FailureMessage, DateTimeOffset CreatedAt, DateTimeOffset? CompletedAt,
    IReadOnlyList<string> Summary, IReadOnlyList<string> Highlights, IReadOnlyList<string> Suggestions, string Locale)
{
    internal bool Supported => TemplateVersion == AiReportContent.Template && PromptVersion == AiReportContent.Prompt;
}

internal static class AiReportContent
{
    internal const string Template = "weekly-online-v2";
    internal const string Prompt = "weekly-select-v2";
    private static readonly string[] Labels =
    [
        "reportContent.message21", "reportContent.message22", "reportContent.message23", "reportContent.message24",
        "reportContent.message25", "online.checkedInUsers", "online.usagePerUser", "online.cancellationRate"
    ];
    private static readonly Dictionary<string, string> SuggestionKeys = new()
    {
        ["CHECK_RESERVATIONS"] = "reportContent.message2", ["CHECK_NOSHOW"] = "reportContent.message3",
        ["CHECK_WAITLIST"] = "reportContent.message4", ["REVIEW_DATA_QUALITY"] = "reportContent.message5"
    };

    internal static AiReportDocument Build(AnalyticsWeeklyEvidence evidence, bool english)
    {
        string Text(string key) => AiText.Message(english, key);
        string Label(AnalyticsMetric metric) => Text(Labels[(int)metric]);
        var identifier = Hash(evidence.ReportId.ToString())[..16];
        var current = evidence.Current;
        var previous = evidence.Previous;
        var facts = new List<AiReportFact>();
        var rows = new List<AiReportMetric>();
        Add("F01", Coverage(Text("reportContent.message6"), current));
        Add("F02", Coverage(Text("reportContent.message7"), previous));

        foreach (var metric in Enum.GetValues<AnalyticsMetric>())
        {
            var index = (int)metric + 1;
            var label = Label(metric);
            var now = AnalyticsMetricValue.Read(current.Summary, metric);
            var then = AnalyticsMetricValue.Read(previous.Summary, metric);
            var rate = metric.ToString().EndsWith("_RATE", StringComparison.Ordinal);
            var units = metric == AnalyticsMetric.USAGE_MINUTES ? Text("reportContent.message11") : "";
            var av = Value(now.Value, rate, units);
            var bv = Value(then.Value, rate, units);
            var af = Fraction(now, rate);
            var bf = Fraction(then, rate);
            var change = Text(evidence.Comparable ? "reportContent.message10" : "reportContent.message9");
            if (evidence.Comparable && evidence.Changes[metric.ToString()] is { Delta: not null } delta)
            {
                change = Signed((rate ? delta.PercentagePoints : delta.Delta)!.Value)
                    + (rate ? Text("reportContent.message12") : units) + Text("reportContent.message13")
                    + (delta.RelativeChange is { } relative ? Signed(relative * 100) + "%" : Text("reportContent.message14"));
                Add($"D{index:00}", label + Text("punctuation.colon") + change + Text("punctuation.period"));
            }

            rows.Add(new(metric.ToString(), label, av, bv, af, bf, change));
            Add($"M{index:00}", label + Text("reportContent.message15") + av + Detail(af) +
                Text("reportContent.message17") + bv + Detail(bf) + Text("punctuation.period"));
        }

        var suggestions = new List<string>();
        if (!evidence.Comparable || current.Quality.Status == "WARN" || previous.Quality.Status == "WARN") suggestions.Add("REVIEW_DATA_QUALITY");
        if (current.Summary.RootReservationCount > 0) suggestions.Add("CHECK_RESERVATIONS");
        if (current.Summary.NoShowDenominator >= evidence.SmallSampleThreshold) suggestions.Add("CHECK_NOSHOW");
        if (current.Summary.WaitlistDenominator > 0 && evidence.CurrentWaitlist.Coverage.Status == "SUFFICIENT" &&
            evidence.CurrentWaitlist.NotifiedConversion.Denominator >= evidence.SmallSampleThreshold)
            suggestions.Add("CHECK_WAITLIST");
        if (!suggestions.Contains("REVIEW_DATA_QUALITY")) suggestions.Add("REVIEW_DATA_QUALITY");

        var trends = new[]
        {
            Chart(AnalyticsMetric.ROOT_RESERVATIONS, Text("reportContent.message18"), Text("reportContent.message19")),
            Chart(AnalyticsMetric.NO_SHOW_RATE, Text("reportContent.message20"), "%"),
            Chart(AnalyticsMetric.CHECKED_IN_USERS, Label(AnalyticsMetric.CHECKED_IN_USERS), Text("trend.users")),
            Chart(AnalyticsMetric.ROOT_CANCELLATION_RATE, Label(AnalyticsMetric.ROOT_CANCELLATION_RATE), "%")
        };
        AddPeriod("current", Text("reportContent.message6"), evidence.CurrentTrends, evidence.CurrentWaitlist);
        AddPeriod("previous", Text("reportContent.message7"), evidence.PreviousTrends, evidence.PreviousWaitlist);
        return new(JsonSerializer.SerializeToElement(evidence, AiText.Wire), rows, facts, trends, suggestions);

        void Add(string id, string text) => facts.Add(new(id + "_" + identifier, text));
        string Coverage(string heading, AnalyticsPeriod period) => $"{heading} {period.DateFrom:yyyy-MM-dd} — {period.DateTo:yyyy-MM-dd} · "
            + Text(period.PeriodStatus == "IN_PROGRESS" ? "online.inProgress" : "online.complete");
        string Detail(string fraction) => fraction.Length == 0 ? "" : Text("reportContent.message16") + fraction + Text("punctuation.closeParenthesis");
        string Value(decimal? value, bool rate, string units) => value is not { } n ? Text("reportContent.message10")
            : rate ? Number(n * 100) + "%" : Number(n) + units;
        AiReportTrend Chart(AnalyticsMetric metric, string title, string unit) => new(title, unit, Points(current, metric), Points(previous, metric));

        void AddPeriod(string period, string title, IReadOnlyList<AnalyticsTrend> series, AnalyticsWaitlistProcess process)
        {
            foreach (var trend in series)
            {
                var context = $"{title} · {Label(Enum.Parse<AnalyticsMetric>(trend.Metric))} · ";
                foreach (var reason in trend.ReasonCodes)
                    Add($"T_{period}_{trend.Metric}_{reason}", context + Text("trend." + reason));
                foreach (var fact in trend.Facts)
                    Add($"{(fact.Type is "MAXIMUM" or "MINIMUM" ? "T_" : "D_T_")}{period}_{fact.Id}", context + fact.Text);
            }
            Add($"P_{period}", title + " · " + AiAnalyticsAnswer.Process(process, english));
        }
    }

    internal static AiReportSelection Validate(string output, AiReportDocument document)
    {
        output = output.Trim();
        if (output.StartsWith("```json", StringComparison.Ordinal) && output.EndsWith("```", StringComparison.Ordinal) && output.Length >= 10)
            output = output[7..^3].Trim();
        using var json = JsonDocument.Parse(output);
        var root = json.RootElement;
        if (root.ValueKind != JsonValueKind.Object || root.EnumerateObject().Count() != 3)
            throw new InvalidDataException("Expected three selection fields.");
        var summary = Ids("summaryFactIds", 1);
        var changes = Ids("changeFactIds", 0);
        var suggestions = Ids("suggestions", 1);
        var known = document.Facts.Select(fact => fact.Id).ToHashSet(StringComparer.Ordinal);
        if (summary.Any(id => !known.Contains(id) || id.StartsWith('D')) || changes.Any(id => !known.Contains(id) || !id.StartsWith('D')) ||
            suggestions.Any(id => !document.AllowedSuggestions.Contains(id, StringComparer.Ordinal)))
            throw new InvalidDataException("Selection references an invalid fact or suggestion.");
        return new(summary, changes, suggestions);

        string[] Ids(string name, int minimum)
        {
            if (!root.TryGetProperty(name, out var values) || values.ValueKind != JsonValueKind.Array ||
                values.GetArrayLength() < minimum || values.GetArrayLength() > 3)
                throw new InvalidDataException("Invalid selection array.");
            var ids = values.EnumerateArray().Select(value => value.ValueKind == JsonValueKind.String
                ? value.GetString()! : throw new InvalidDataException("Expected a selection ID.")).ToArray();
            if (ids.Distinct(StringComparer.Ordinal).Count() != ids.Length) throw new InvalidDataException("Duplicate selection ID.");
            return ids;
        }
    }

    internal static string[] Statements(AiReportDocument document, IReadOnlyList<string> ids)
    {
        var facts = document.Facts.ToDictionary(fact => fact.Id, fact => fact.Text, StringComparer.Ordinal);
        return ids.Where(facts.ContainsKey).Select(id => $"[{id}] {facts[id]}").ToArray();
    }

    internal static string[] Suggest(AiReportSelection selection, bool english) => selection.Suggestions.Where(SuggestionKeys.ContainsKey)
        .Select(id => AiText.Message(english, SuggestionKeys[id])).ToArray();

    internal static string Hash(string text) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(text)));

    private static string Fraction(AnalyticsMetricValue value, bool rate) => rate ? $"{value.Numerator} / {value.Denominator}" : "";
    private static string Number(decimal value) => Math.Round(value, 2, MidpointRounding.AwayFromZero).ToString("0.##", CultureInfo.InvariantCulture);
    private static string Signed(decimal value) => (value > 0 ? "+" : "") + Number(value);
    private static AiReportPoint[] Points(AnalyticsPeriod period, AnalyticsMetric metric) => period.Daily.Select(day => new AiReportPoint(
        day.BusinessDate.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture), AnalyticsMetricValue.Read(day.Metrics, metric).Value *
            (metric.ToString().EndsWith("_RATE", StringComparison.Ordinal) ? 100 : 1))).ToArray();
}
