using System.Globalization;
using System.Text.Json;
using LibSeat.Api;
using Microsoft.Extensions.Logging.Abstractions;
using Npgsql;
using NpgsqlTypes;

var writerSettings = new NpgsqlConnectionStringBuilder
{
    Host = "127.0.0.1", Port = 15443, Database = "libseat", Username = "libseat",
    Password = Required("LIBSEAT_CONTRACT_DB_PASSWORD")
};
var readerSettings = new NpgsqlConnectionStringBuilder(writerSettings.ConnectionString)
{
    Username = "libseat_contract_reader", Password = Required("LIBSEAT_CONTRACT_READER_PASSWORD")
};
await using var writer = NpgsqlDataSource.Create(writerSettings.ConnectionString);
await using var readData = NpgsqlDataSource.Create(readerSettings.ConnectionString);
await using var connection = new AnalyticsConnection(readerSettings.ConnectionString, NullLogger<AnalyticsConnection>.Instance);
var admin = Guid.Parse("b0000000-0000-0000-0000-000000000001");
var accounts = new AuthAccounts(writer);
var clock = new ManualClock();
var service = new AnalyticsService(connection, accounts, clock);
var ct = CancellationToken.None;

foreach (var filename in new[] { "cases.json", "extensions.json" })
{
    using var document = Load(filename);
    foreach (var item in document.RootElement.GetProperty("cases").EnumerateArray())
    {
        var label = item.GetProperty("case_id").GetString()!;
        clock.Now = item.GetProperty("as_of").GetDateTimeOffset().ToUniversalTime();
        var day = ReadDate(item);
        var query = new AnalyticsQuery(day, day);
        await WithFixtureAsync(item, async () =>
        {
            var response = await service.DashboardAsync(admin, query, true, true, ct);
            var dashboard = RequireData(response, label);
            VerifyMetrics(item.GetProperty("expected_metrics"), dashboard.Period.Summary, label);
            Check(dashboard.Metadata.AsOf == clock.Now && dashboard.Hours.Count == 24 &&
                dashboard.Hours.Sum(hour => hour.UsageSeconds) == dashboard.Period.Summary.UsageSeconds, label + " snapshot and hours");
            Check(dashboard.Period.Daily.Single().Metrics == dashboard.Period.Summary &&
                dashboard.Period.Buckets.Single().Metrics == dashboard.Period.Summary, label + " daily and bucket");
            if (item.TryGetProperty("expected_hours", out var hours))
                Check(dashboard.Hours.Select(hour => hour.UsageSeconds).SequenceEqual(hours.EnumerateArray().Select(hour => hour.GetInt64())), label + " hourly split");
            var warnings = item.TryGetProperty("expected_warnings", out var expectedWarnings);
            Check(dashboard.Period.Quality.Status == (warnings ? "WARN" : "PASS"), label + " data quality");
            if (warnings)
                Check(dashboard.Period.Quality.Issues.Select(issue => issue.Code)
                    .SequenceEqual(expectedWarnings.EnumerateArray().Select(issue => issue.GetString()!)), label + " warning codes");
            if (item.TryGetProperty("expected_by_library", out var libraries))
            {
                foreach (var library in libraries.EnumerateObject())
                {
                    var filtered = await service.DashboardAsync(admin, query with { LibraryId = Guid.Parse(library.Name), Floor = 0, Area = "QUIET" },
                        false, true, ct);
                    VerifyMetrics(library.Value, RequireData(filtered, label).Period.Summary, label + " library totals");
                    Check(filtered.Data!.Hours.Count == 0, label + " hours are optional");
                }
            }
            if (label == "today_in_progress")
                Check(dashboard.Period.PeriodStatus == "IN_PROGRESS", label);
            if (label == "empty_records")
                Check(dashboard.Period.DataStatus == "EMPTY" && dashboard.Period.Summary.UsageMinutesPerCheckedInUser is null, label);
        });
    }
}
Console.WriteLine("27 shared fixed-clock analytics snapshots passed.");

using (var invalid = Load("invalid.json"))
{
    foreach (var item in invalid.RootElement.GetProperty("cases").EnumerateArray())
    {
        var label = item.GetProperty("case_id").GetString();
        var fixture = item.GetProperty("input");
        clock.Now = fixture.GetProperty("as_of").GetDateTimeOffset().ToUniversalTime();
        if (label is "duplicate_key" or "missing_parent")
        {
            var code = label == "duplicate_key" ? PostgresErrorCodes.UniqueViolation : PostgresErrorCodes.ForeignKeyViolation;
            await ExpectPgErrorAsync(() => WithFixtureAsync(fixture, () => Task.CompletedTask), code);
            continue;
        }

        await WithFixtureAsync(fixture, async () =>
        {
            var day = ReadDate(fixture);
            var failed = await service.DashboardAsync(admin, new(day, day), false, true, ct);
            Check(failed.Code == "C0002" && failed.Reason == "ANALYTICS_DATA_INVALID", label!);
            var issues = (IReadOnlyDictionary<string, long>)failed.Details!["issues"];
            Check(issues.ContainsKey(label == "cycle" ? "RENEWAL_CYCLE" : "INVALID_INTERVAL"), label + " only issue codes/counts");
        });
    }
}

var libraryId = Guid.NewGuid();
var seatId = Guid.NewGuid();
var studentId = Guid.Parse("b0000000-0000-0000-0000-000000000011");
var bookingId = Guid.NewGuid();
var waitlistId = Guid.NewGuid();
try
{
    await WriteAsync("""
        INSERT INTO libraries (library_id,name) VALUES (@library,'Analytics Fixed Clock');
        INSERT INTO seats (seat_id,library_id,seat_no,floor,area) VALUES (@seat,@library,'FIXED',0,'QUIET');
        INSERT INTO reservations (user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at)
        VALUES (@student,@seat,'2026-11-28','09:00','10:00','COMPLETED','2026-11-28 09:00+08','2026-11-28 10:00+08'),
               (@student,@seat,'2026-11-29','09:00','09:30','COMPLETED','2026-11-29 09:00+08','2026-11-29 09:30+08'),
               (@student,@seat,'2026-11-30','09:00','09:30','COMPLETED','2026-11-30 09:00+08','2026-11-30 09:30+08'),
               (@student,@seat,'2026-12-01','09:00','09:30','CANCELLED',NULL,NULL);
        INSERT INTO reservations (reservation_id,user_id,seat_id,date,start_time,end_time,status)
        VALUES (@booking,@student,@seat,'2026-12-01','10:00','11:00','ACTIVE');
        """, ("library", libraryId), ("seat", seatId), ("student", studentId), ("booking", bookingId));
    clock.Now = DateTimeOffset.Parse("2026-12-01T13:00:00Z", CultureInfo.InvariantCulture);
    var query = new AnalyticsQuery(new(2026, 11, 28), new(2026, 12, 1), libraryId, Granularity: "WEEK");
    var week = RequireData(await service.DashboardAsync(admin, query, true, true, ct), "week");
    Check(week.Period.PeriodStatus == "IN_PROGRESS" && week.Period.Summary.CheckedInUserCount == 1 &&
        week.Period.Daily.Sum(day => day.Metrics.CheckedInUserCount) == 3 &&
        week.Period.Buckets.Select(bucket => bucket.Metrics.CheckedInUserCount).SequenceEqual(new long[] { 1, 1 }), "deduplicate within each scope");
    Check(week.Period.Summary.UsageMinutesPerCheckedInUser == 120 && week.Period.Summary.RootCancellationNumerator == 1 &&
        week.Period.Summary.RootCancellationDenominator == 5 && week.Period.Summary.RootCancellationRate == 0.2m, "usage per person and cancellation fraction");
    Check(week.Period.Buckets.Select(bucket => bucket.DateTo.Day).SequenceEqual(new[] { 29, 1 }), "Monday week boundaries");
    var month = RequireData(await service.DashboardAsync(admin, query with { Granularity = "MONTH" }, false, true, ct), "month");
    Check(month.Period.Buckets.Select(bucket => bucket.Metrics.CheckedInUserCount).SequenceEqual(new long[] { 1, 0 }) &&
        month.Period.Buckets.Select(bucket => bucket.DateTo.Day).SequenceEqual(new[] { 30, 1 }), "month boundaries and distinct users");

    var options = new AnalyticsComparisonQuery(null, null, AnalyticsMetric.ROOT_CANCELLATION_RATE, true, true, true, false);
    var ongoing = RequireData(await service.CompareAsync(admin, query, options, true, ct), "ongoing comparison");
    Check(!ongoing.Comparable && ongoing.Ranking.Count == 0 && ongoing.Changes.Values.All(change => change is null),
        "ongoing period suppresses differences and comparative ranking");
    var ranking = RequireData(await service.CompareAsync(admin, query, options with { Compare = false }, true, ct), "current ranking");
    Check(ranking.Ranking.Single().Value == 0.2m && ranking.Previous is null, "current-only ranking includes the ongoing period");
    var trend = RequireData(await service.TrendsAsync(admin, query, AnalyticsMetric.ROOT_RESERVATIONS, true, ct), "daily trend");
    Check(trend.Metadata.AsOf == clock.Now && trend.ExcludedDates.SequenceEqual(new[] { query.To }) &&
        trend.ValidSampleCount == 3 && trend.Facts.All(fact => fact.Dates.Count == 3), "trends exclude the ongoing day");

    await WriteAsync("""
        INSERT INTO waitlists (waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at)
        VALUES (@wait,@student,@seat,'2026-12-01','09:00','10:00','CONVERTED','2026-12-02 00:00+08');
        INSERT INTO waitlist_events (waitlist_id,occurred_at,to_status,event_type)
        VALUES (@wait,'2026-12-01 20:00+08','WAITING','CREATED');
        INSERT INTO waitlist_events (waitlist_id,occurred_at,from_status,to_status,event_type,offered_start_time,offered_end_time,notification_deadline)
        VALUES (@wait,'2026-12-01 21:00+08','WAITING','NOTIFIED','NOTIFIED','09:00','10:00','2026-12-01 21:05+08');
        INSERT INTO waitlist_events (waitlist_id,occurred_at,from_status,to_status,event_type,terminal_reason,conversion_source)
        VALUES (@wait,'2026-12-01 21:01+08','NOTIFIED','CONVERTED','TERMINATED','CONVERTED','RESERVATION_MATCH');
        """, ("wait", waitlistId), ("seat", seatId), ("student", studentId));
    var timeline = RequireData(await service.WaitlistEventsAsync(admin, waitlistId, 2, 1, true, ct), "timeline cutoff");
    var process = RequireData(await service.WaitlistProcessAsync(admin, query, true, ct), "process cutoff");
    Check(timeline.Metadata.AsOf == process.Metadata.AsOf && timeline.Complete && timeline.Total == 2 &&
        timeline.Items.Single().GetProperty("type").GetString() == "NOTIFIED" && process.PendingNotifiedCount == 1,
        "event at cutoff is included; future termination stays pending");
    AnalyticsTrendChecks.Verify(trend, Check);

    clock.Now = clock.Now.AddDays(1);
    clock.OnCutoff = () =>
    {
        using var update = writer.CreateCommand("UPDATE reservations SET status = 'CANCELLED' WHERE reservation_id = @booking");
        update.Parameters.AddWithValue("booking", bookingId);
        update.ExecuteNonQuery();
    };
    var snapshot = RequireData(await service.CompareAsync(admin, query, options, true, ct), "comparison snapshot");
    var updated = RequireData(await service.DashboardAsync(admin, query, false, true, ct), "after snapshot");
    Check(snapshot.Metadata.AsOf == clock.Now && snapshot.Current.Summary.ActiveRootCount == 1 && updated.Period.Summary.ActiveRootCount == 0 &&
        snapshot.Previous!.Summary.RootReservationCount == 0 && snapshot.Changes["ROOT_CANCELLATION_RATE"]!.ReasonCode == "ZERO_DENOMINATOR" &&
        snapshot.Ranking.Single().Value == 0.2m && updated.Period.Summary.RootCancellationRate == 0.4m,
        "comparison and ranking share a snapshot isolated from a concurrent writer");
}
finally
{
    await WriteAsync("""
        DELETE FROM waitlists WHERE seat_id = @seat;
        DELETE FROM reservations WHERE seat_id = @seat;
        DELETE FROM seats WHERE seat_id = @seat;
        DELETE FROM libraries WHERE library_id = @library;
        """, ("seat", seatId), ("library", libraryId));
}
Console.WriteLine("Analytics grouping, comparison, daily trends, event cutoff, and concurrent writer isolation passed.");

foreach (var sql in new[] { "UPDATE reservations SET status = 'ACTIVE'", "SELECT email FROM users",
                             "SELECT qr_token FROM seats", "CREATE TABLE public.no_analytics_write(id int)" })
{
    await ExpectPgErrorAsync(async () =>
    {
        await using var forbidden = readData.CreateCommand(sql);
        await forbidden.ExecuteNonQueryAsync();
    }, PostgresErrorCodes.InsufficientPrivilege);
}

var observed = await connection.ReadAsync("filters", true, async (transaction, token) =>
{
    await using var command = new NpgsqlCommand("""
        SELECT current_setting('transaction_isolation') || ':' || current_setting('transaction_read_only')
            || ':' || current_setting('recursive_worktable_factor')
        """, transaction.Connection, transaction);
    return (string)(await command.ExecuteScalarAsync(token))!;
}, _ => Task.CompletedTask, ct);
Check(observed.Data == "repeatable read:on:1", "database transaction actually uses read-only repeatable read");

var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
var active = new SemaphoreSlim(0, 2);
var holders = Enumerable.Range(0, 2).Select(_ => connection.ReadAsync("hold", true, async (_, token) =>
{
    active.Release();
    await release.Task.WaitAsync(token);
    return "ok";
}, _ => Task.CompletedTask, ct)).ToArray();
try
{
    Check(await active.WaitAsync(TimeSpan.FromSeconds(3)) && await active.WaitAsync(TimeSpan.FromSeconds(3)), "both reader slots acquired");
    var pending = Enumerable.Range(0, 3).Select(_ => connection.ReadAsync("queued", true,
        (_, _) => Task.FromResult("ok"), _ => Task.CompletedTask, ct)).ToArray();
    var excess = await connection.ReadAsync("admission", true, (_, _) => Task.FromResult("ok"), _ => Task.CompletedTask, ct);
    Check(excess.Reason == "ANALYTICS_BUSY" && (await Task.WhenAll(pending)).All(result => result.Reason == "ANALYTICS_BUSY"),
        "admission and connection wait budgets");
}
finally
{
    release.TrySetResult();
    await Task.WhenAll(holders);
    active.Dispose();
}

var sleeping = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
var pendingTimeout = connection.ReadAsync("timeout", true, async (transaction, token) =>
{
    await using var command = new NpgsqlCommand("SELECT pg_sleep(10)", transaction.Connection, transaction);
    var query = command.ExecuteNonQueryAsync(token);
    sleeping.SetResult();
    await query;
    return "unexpected response";
}, _ => Task.CompletedTask, ct);
await sleeping.Task.WaitAsync(TimeSpan.FromSeconds(3));
var bookings = await new ReservationService(writer, clock).ListAsync(studentId, null, null, null, 1, 20, true, ct);
Check(bookings.Code == "00000" && !pendingTimeout.IsCompleted, "business reservations remain available during analytics timeout");
var timeout = await pendingTimeout;
Check(timeout.Code == "C0002" && timeout.Reason == "ANALYTICS_TIMEOUT", "database query timeout");
Check((await service.FiltersAsync(admin, true, ct)).Code == "00000", "analytics pool recovers after timeout");

var unreachable = new NpgsqlConnectionStringBuilder(readerSettings.ConnectionString) { Port = 1 };
await using var offline = new AnalyticsConnection(unreachable.ConnectionString, NullLogger<AnalyticsConnection>.Instance);
var unavailable = await new AnalyticsService(offline, accounts, clock).FiltersAsync(admin, true, ct);
Check(unavailable.Code == "C0002" && unavailable.Reason == "ANALYTICS_UNAVAILABLE", "unreachable reader is unavailable");
Console.WriteLine("Reader privileges, transaction settings, saturation, and timeout recovery passed.");

async Task WithFixtureAsync(JsonElement item, Func<Task> verify)
{
    var reservations = item.GetProperty("reservations");
    var waitlists = item.GetProperty("waitlists");
    var all = reservations.EnumerateArray().Concat(waitlists.EnumerateArray()).ToArray();
    await using var database = await writer.OpenConnectionAsync();
    await using (var transaction = await database.BeginTransactionAsync())
    {
        await using var command = new NpgsqlCommand("""
            CREATE TEMP TABLE analytics_fixture ON COMMIT DROP AS
            SELECT DISTINCT library_id, seat_id, user_id FROM jsonb_to_recordset(@sources)
                AS s(library_id uuid, seat_id uuid, user_id uuid);
            INSERT INTO libraries (library_id,name)
                SELECT DISTINCT library_id,library_id::text FROM analytics_fixture;
            INSERT INTO users (user_id,user_no,real_name,email,password_hash,status)
                SELECT DISTINCT user_id,left(user_id::text,20),'Fixture',user_id||'@fixture.test','fixture','ACTIVE'::user_status FROM analytics_fixture;
            INSERT INTO seats (seat_id,library_id,seat_no,floor,area)
                SELECT DISTINCT seat_id,library_id,left(seat_id::text,20),0,'QUIET'::seat_area FROM analytics_fixture;
            INSERT INTO reservations (reservation_id,parent_id,user_id,seat_id,date,start_time,end_time,status,checkin_at,completed_at)
                SELECT reservation_id,parent_id,user_id,seat_id,date,start_time,end_time,status::reservation_status,checkin_at,completed_at
                FROM jsonb_to_recordset(@reservations) AS r(reservation_id uuid,parent_id uuid,user_id uuid,seat_id uuid,date date,
                    start_time time,end_time time,status text,checkin_at timestamptz,completed_at timestamptz);
            INSERT INTO waitlists (waitlist_id,user_id,seat_id,date,start_time,end_time,status,expires_at)
                SELECT waitlist_id,user_id,seat_id,date,start_time,end_time,status::waitlist_status,expires_at
                FROM jsonb_to_recordset(@waitlists) AS w(waitlist_id uuid,user_id uuid,seat_id uuid,date date,
                    start_time time,end_time time,status text,expires_at timestamptz);
            """, database, transaction);
        command.Parameters.Add("sources", NpgsqlDbType.Jsonb).Value = JsonSerializer.Serialize(all);
        command.Parameters.Add("reservations", NpgsqlDbType.Jsonb).Value = reservations.GetRawText();
        command.Parameters.Add("waitlists", NpgsqlDbType.Jsonb).Value = waitlists.GetRawText();
        await command.ExecuteNonQueryAsync();
        await transaction.CommitAsync();
    }
    try
    {
        await verify();
    }
    finally
    {
        await WriteAsync("""
            DELETE FROM waitlists WHERE seat_id = ANY(@seats);
            DELETE FROM reservations WHERE seat_id = ANY(@seats);
            DELETE FROM seats WHERE seat_id = ANY(@seats);
            DELETE FROM libraries WHERE library_id = ANY(@libraries);
            DELETE FROM users WHERE user_id = ANY(@users);
            """, ("seats", Ids("seat_id")), ("libraries", Ids("library_id")), ("users", Ids("user_id")));
    }

    Guid[] Ids(string key) => all.Select(record => record.GetProperty(key).GetGuid()).Distinct().ToArray();
}

async Task WriteAsync(string sql, params (string Name, object Value)[] parameters)
{
    await using var command = writer.CreateCommand(sql);
    foreach (var (name, value) in parameters) command.Parameters.AddWithValue(name, value);
    await command.ExecuteNonQueryAsync();
}

static DateOnly ReadDate(JsonElement item) =>
    DateOnly.ParseExact(item.GetProperty("business_date").GetString()!, "yyyy-MM-dd", CultureInfo.InvariantCulture);

static JsonDocument Load(string filename) => JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "fixtures", filename)));

static string Required(string key) => Environment.GetEnvironmentVariable(key) ?? throw new InvalidOperationException("Set " + key);

static T RequireData<T>(ApiResult<T> result, string label) where T : class =>
    result.Data ?? throw new InvalidOperationException($"{label} returned {result.Code}/{result.Reason}");

static void Check(bool condition, string label)
{
    if (!condition) throw new InvalidOperationException("Analytics check failed: " + label);
}

static async Task ExpectPgErrorAsync(Func<Task> action, string code)
{
    try { await action(); }
    catch (PostgresException error) when (error.SqlState == code) { return; }
    throw new InvalidOperationException("Expected PostgreSQL SQLSTATE " + code);
}

static void VerifyMetrics(JsonElement expected, AnalyticsMetrics metrics, string label)
{
    Check(metrics.RootReservationCount == Count("root_reservation_count") && metrics.ActiveRootCount == Count("active_root_count") &&
        metrics.CancelledRootCount == Count("cancelled_root_count") && metrics.PendingWaitlistCount == Count("pending_waitlist_count") &&
        metrics.UsageSeconds == Count("usage_seconds") && Math.Abs(metrics.UsageMinutes - expected.GetProperty("usage_minutes").GetDecimal()) < 0.000000009m,
        label + " counts and duration");
    Ratio("checkin_rate", metrics.CheckinNumerator, metrics.CheckinDenominator, metrics.CheckinRate);
    Ratio("no_show_rate", metrics.NoShowNumerator, metrics.NoShowDenominator, metrics.NoShowRate);
    Ratio("waitlist_conversion_rate", metrics.WaitlistNumerator, metrics.WaitlistDenominator, metrics.WaitlistConversionRate);

    long Count(string key) => expected.GetProperty(key).GetInt64();
    void Ratio(string key, long numerator, long denominator, decimal? value)
    {
        var rate = expected.GetProperty(key);
        var expectedValue = rate.GetProperty("value");
        Check(numerator == rate.GetProperty("numerator").GetInt64() && denominator == rate.GetProperty("denominator").GetInt64() &&
            value == (expectedValue.ValueKind == JsonValueKind.Null ? null : expectedValue.GetDecimal()), label + " " + key);
    }
}

sealed class ManualClock : TimeProvider
{
    private int reads;
    internal DateTimeOffset Now { get; set; }
    internal Action? OnCutoff { private get; set { field = value; reads = 0; } }

    public override DateTimeOffset GetUtcNow()
    {
        // Business authorization reads the clock once before the dashboard establishes its snapshot.
        if (OnCutoff is { } update && ++reads == 2)
        {
            OnCutoff = null;
            update();
        }
        return Now;
    }
}
