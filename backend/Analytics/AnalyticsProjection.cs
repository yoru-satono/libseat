using System.Globalization;
using System.Text.Json;

namespace LibSeat.Api;

internal sealed class AnalyticsProjection
{
    private const long MaxSafeInteger = 9_007_199_254_740_991;

    private readonly record struct Counts(long Roots, long Checked, long NoShow, long Active, long Cancelled,
        long Seconds, long Converted, long Expired, long Pending)
    {
        internal string DataStatus => Roots + Converted + Expired + Pending == 0 ? "EMPTY" : "HAS_RECORDS";

        internal Counts Add(Counts other) => new(
            Safe(Roots + other.Roots), Safe(Checked + other.Checked), Safe(NoShow + other.NoShow),
            Safe(Active + other.Active), Safe(Cancelled + other.Cancelled), Safe(Seconds + other.Seconds),
            Safe(Converted + other.Converted), Safe(Expired + other.Expired), Safe(Pending + other.Pending));

        internal AnalyticsMetrics Metrics(long users)
        {
            var determined = Safe(Checked + NoShow);
            var terminal = Safe(Converted + Expired);
            return new(Roots, Checked, NoShow, Active, Cancelled, Seconds, Math.Round(Seconds / 60m, 8, MidpointRounding.AwayFromZero),
                Converted, Expired, Pending, Checked, determined, Divide(Checked, determined),
                NoShow, determined, Divide(NoShow, determined), Converted, terminal, Divide(Converted, terminal),
                users, Divide(Seconds, 60m * users), Cancelled, Roots, Divide(Cancelled, Roots));
        }
    }

    private readonly Dictionary<DateOnly, Counts> counts = [];
    private readonly Dictionary<Guid, Dictionary<DateOnly, Counts>> byLibrary = [];
    private readonly Dictionary<(DateOnly From, DateOnly To, Guid? Library, DateOnly? Day, DateOnly? Bucket), long> users = [];
    private readonly List<(DateOnly Date, string Code, long Count)> warnings = [];
    private readonly Dictionary<(DateOnly Date, int Hour), long> hours = [];

    internal AnalyticsProjection(string json)
    {
        using var document = JsonDocument.Parse(json);
        var facts = document.RootElement;
        ReadQuality(facts.GetProperty("issues"));
        foreach (var row in facts.GetProperty("daily").EnumerateArray())
        {
            var day = ReadDate(row, "date");
            var library = row.GetProperty("library_id").GetGuid();
            var values = new Counts(Number(row, "roots"), Number(row, "checked"), Number(row, "no_show"),
                Number(row, "active"), Number(row, "cancelled"), Number(row, "seconds"), Number(row, "converted"),
                Number(row, "expired"), Number(row, "pending"));
            counts[day] = counts.GetValueOrDefault(day).Add(values);
            if (!byLibrary.TryGetValue(library, out var daily)) byLibrary.Add(library, daily = []);
            daily.Add(day, values);
        }

        // PostgreSQL computes distinct people independently for every period and grouping.
        foreach (var row in facts.GetProperty("userCounts").EnumerateArray())
        {
            var library = row.GetProperty("library_id");
            users.Add((ReadDate(row, "from_day"), ReadDate(row, "to_day"),
                library.ValueKind == JsonValueKind.Null ? null : library.GetGuid(),
                OptionalDate(row, "date"), OptionalDate(row, "bucket_date")), Number(row, "users"));
        }

        foreach (var row in facts.GetProperty("hours").EnumerateArray())
        {
            var key = (ReadDate(row, "date"), row.GetProperty("slot").GetInt32());
            hours[key] = Safe(hours.GetValueOrDefault(key) + Number(row, "seconds"));
        }
    }

    internal AnalyticsPeriod Period(AnalyticsQuery query, DateOnly today)
    {
        var issues = warnings.Where(warning => warning.Date >= query.From && warning.Date <= query.To)
            .GroupBy(warning => warning.Code, StringComparer.Ordinal)
            .OrderBy(group => group.Key, StringComparer.Ordinal)
            .Select(group => new AnalyticsIssue(group.Key, group.Aggregate(0L, (total, issue) => Safe(total + issue.Count))))
            .ToArray();
        var quality = new AnalyticsQuality(issues.Length == 0 ? "PASS" : "WARN", issues);
        var daily = new List<AnalyticsDay>();
        var buckets = new List<AnalyticsBucket>();
        var total = new Counts();
        for (var start = query.From; ;)
        {
            var (boundary, end) = BucketRange(start, query.To, query.Granularity);
            var bucket = new Counts();
            for (var day = start; ; day = day.AddDays(1))
            {
                var item = counts.GetValueOrDefault(day);
                daily.Add(new(day, Status(day, today), item.DataStatus, item.Metrics(users.GetValueOrDefault((query.From, query.To, null, day, null)))));
                total = total.Add(item);
                bucket = bucket.Add(item);
                if (day == end) break;
            }
            buckets.Add(new(start, end, Status(end, today), bucket.DataStatus, bucket.Metrics(users.GetValueOrDefault((query.From, query.To, null, null, boundary)))));
            if (end == query.To) break;
            start = end.AddDays(1);
        }
        return new(query.From, query.To, Status(query.To, today), total.DataStatus, quality,
            total.Metrics(users.GetValueOrDefault((query.From, query.To, null, null, null))), daily, query.Granularity, buckets);
    }

    internal AnalyticsMetrics LibrarySummary(AnalyticsQuery query, Guid library)
    {
        var total = new Counts();
        if (byLibrary.TryGetValue(library, out var daily))
        {
            foreach (var (date, values) in daily)
                if (date >= query.From && date <= query.To) total = total.Add(values);
        }
        return total.Metrics(users.GetValueOrDefault((query.From, query.To, library, null, null)));
    }

    private void ReadQuality(JsonElement issues)
    {
        var errors = new SortedDictionary<string, long>(StringComparer.Ordinal);
        foreach (var row in issues.EnumerateArray())
        {
            var code = row.GetProperty("code").GetString()!;
            var count = Number(row, "count");
            if (row.GetProperty("severity").GetString() == "ERROR")
            {
                errors.TryGetValue(code, out var current);
                errors[code] = Safe(current + count);
            }
            else warnings.Add((ReadDate(row, "date"), code, count));
        }
        if (errors.Count != 0)
            throw new AnalyticsFailure("C0002", "ANALYTICS_DATA_INVALID", new Dictionary<string, object> { ["issues"] = errors });
    }

    internal IReadOnlyList<AnalyticsHour> Hours(IReadOnlyList<AnalyticsDay> days)
    {
        var result = new List<AnalyticsHour>(days.Count * 24);
        foreach (var day in days)
        {
            for (var hour = 0; hour < 24; hour++)
                result.Add(new(day.BusinessDate, hour, hours.GetValueOrDefault((day.BusinessDate, hour))));
        }
        return result;
    }

    private static (DateOnly Boundary, DateOnly End) BucketRange(DateOnly from, DateOnly to, string grain)
    {
        var boundary = grain switch
        {
            "WEEK" => from.AddDays(-((int)from.DayOfWeek + 6) % 7),
            "MONTH" => new DateOnly(from.Year, from.Month, 1),
            _ => from
        };
        var days = grain switch
        {
            "WEEK" => 6,
            "MONTH" => DateTime.DaysInMonth(from.Year, from.Month) - 1,
            _ => 0
        };
        return (boundary, boundary.AddDays(Math.Min(days, to.DayNumber - boundary.DayNumber)));
    }

    private static DateOnly ReadDate(JsonElement row, string name) =>
        DateOnly.ParseExact(row.GetProperty(name).GetString()!, "yyyy-MM-dd", CultureInfo.InvariantCulture);

    private static DateOnly? OptionalDate(JsonElement row, string name) =>
        row.GetProperty(name).ValueKind == JsonValueKind.Null ? null : ReadDate(row, name);

    internal static string Status(DateOnly end, DateOnly today) => end == today ? "IN_PROGRESS" : "COMPLETE";

    internal static long Number(JsonElement row, string name) => row.GetProperty(name).TryGetInt64(out var number)
        ? Safe(number) : throw AnalyticsFailure.Unavailable("ANALYTICS_NUMERIC_OVERFLOW");

    internal static long Safe(long value) => value is >= 0 and <= MaxSafeInteger
        ? value : throw AnalyticsFailure.Unavailable("ANALYTICS_NUMERIC_OVERFLOW");

    internal static decimal? Divide(long numerator, decimal denominator) =>
        denominator == 0 ? null : Math.Round(numerator / denominator, 8, MidpointRounding.AwayFromZero);
}
