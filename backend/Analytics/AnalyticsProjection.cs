using System.Globalization;
using System.Text.Json;

namespace LibSeat.Api;

internal static class AnalyticsProjection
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

    internal static (AnalyticsPeriod Period, IReadOnlyList<AnalyticsHour> Hours) Dashboard(string json,
        AnalyticsQuery query, DateOnly today, bool includeHours)
    {
        using var document = JsonDocument.Parse(json);
        var facts = document.RootElement;
        var quality = ReadQuality(facts.GetProperty("issues"));
        var counts = new Dictionary<DateOnly, Counts>();
        foreach (var row in facts.GetProperty("daily").EnumerateArray())
        {
            var day = ReadDate(row, "date");
            var values = new Counts(Number(row, "roots"), Number(row, "checked"), Number(row, "no_show"),
                Number(row, "active"), Number(row, "cancelled"), Number(row, "seconds"), Number(row, "converted"),
                Number(row, "expired"), Number(row, "pending"));
            counts[day] = counts.GetValueOrDefault(day).Add(values);
        }

        // Null library_id denotes the SQL grouping across all libraries in the filtered data.
        // Distinct people are computed for each grouping by PostgreSQL, never by adding daily counts.
        var users = new Dictionary<(DateOnly? Day, DateOnly? Bucket), long>();
        foreach (var row in facts.GetProperty("userCounts").EnumerateArray())
        {
            if (row.GetProperty("library_id").ValueKind != JsonValueKind.Null) continue;
            users.Add((OptionalDate(row, "date"), OptionalDate(row, "bucket_date")), Number(row, "users"));
        }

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
                daily.Add(new(day, Status(day, today), item.DataStatus, item.Metrics(users.GetValueOrDefault((day, null)))));
                total = total.Add(item);
                bucket = bucket.Add(item);
                if (day == end) break;
            }
            buckets.Add(new(start, end, Status(end, today), bucket.DataStatus, bucket.Metrics(users.GetValueOrDefault((null, boundary)))));
            if (end == query.To) break;
            start = end.AddDays(1);
        }
        var period = new AnalyticsPeriod(query.From, query.To, Status(query.To, today), total.DataStatus, quality,
            total.Metrics(users.GetValueOrDefault((null, null))), daily, query.Granularity, buckets);
        return (period, includeHours ? ReadHours(facts.GetProperty("hours"), daily) : []);
    }

    private static AnalyticsQuality ReadQuality(JsonElement issues)
    {
        var errors = new SortedDictionary<string, long>(StringComparer.Ordinal);
        var warnings = new SortedDictionary<string, long>(StringComparer.Ordinal);
        foreach (var row in issues.EnumerateArray())
        {
            var target = row.GetProperty("severity").GetString() == "ERROR" ? errors : warnings;
            var code = row.GetProperty("code").GetString()!;
            target.TryGetValue(code, out var count);
            target[code] = Safe(count + Number(row, "count"));
        }
        if (errors.Count != 0)
            throw new AnalyticsFailure("C0002", "ANALYTICS_DATA_INVALID", new Dictionary<string, object> { ["issues"] = errors });
        return new(warnings.Count == 0 ? "PASS" : "WARN", warnings.Select(issue => new AnalyticsIssue(issue.Key, issue.Value)).ToArray());
    }

    private static List<AnalyticsHour> ReadHours(JsonElement hours, List<AnalyticsDay> days)
    {
        var values = new Dictionary<(DateOnly, int), long>();
        foreach (var row in hours.EnumerateArray())
        {
            var key = (ReadDate(row, "date"), row.GetProperty("slot").GetInt32());
            values[key] = Safe(values.GetValueOrDefault(key) + Number(row, "seconds"));
        }
        var result = new List<AnalyticsHour>(days.Count * 24);
        foreach (var day in days)
        {
            for (var hour = 0; hour < 24; hour++)
                result.Add(new(day.BusinessDate, hour, values.GetValueOrDefault((day.BusinessDate, hour))));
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

    private static string Status(DateOnly end, DateOnly today) => end == today ? "IN_PROGRESS" : "COMPLETE";

    private static long Number(JsonElement row, string name) => row.GetProperty(name).TryGetInt64(out var number)
        ? Safe(number) : throw AnalyticsFailure.Unavailable("ANALYTICS_NUMERIC_OVERFLOW");

    private static long Safe(long value) => value is >= 0 and <= MaxSafeInteger
        ? value : throw AnalyticsFailure.Unavailable("ANALYTICS_NUMERIC_OVERFLOW");

    private static decimal? Divide(long numerator, decimal denominator) =>
        denominator == 0 ? null : Math.Round(numerator / denominator, 8, MidpointRounding.AwayFromZero);
}
