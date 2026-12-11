using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed partial class AnalyticsService
{
    private static readonly string OnlineSql = LoadSql("online");
    internal static readonly TimeZoneInfo BusinessZone = TimeZoneInfo.FindSystemTimeZoneById("Asia/Shanghai");
    private readonly AnalyticsConnection connection;
    private readonly AuthAccounts accounts;
    private readonly TimeProvider clock;
    private readonly int smallSampleThreshold;

    internal AnalyticsService(AnalyticsConnection connection, AuthAccounts accounts, TimeProvider clock, int smallSampleThreshold = 20)
    {
        this.connection = connection;
        this.accounts = accounts;
        this.clock = clock;
        ArgumentOutOfRangeException.ThrowIfLessThan(smallSampleThreshold, 1);
        this.smallSampleThreshold = smallSampleThreshold;
    }

    internal Task<ApiResult<AnalyticsFilters>> FiltersAsync(Guid adminId, bool english, CancellationToken ct) =>
        ReadAsync(adminId, "filters", english, async (transaction, token) =>
        {
            var libraries = await ReadLibrariesAsync(transaction, token);
            await using var command = new NpgsqlCommand("""
                SELECT DISTINCT library_id, floor, area::text
                FROM seats ORDER BY library_id, floor, area::text
                """, transaction.Connection, transaction);
            await using var reader = await command.ExecuteReaderAsync(token);
            var locations = new List<AnalyticsLocation>();
            while (await reader.ReadAsync(token))
                locations.Add(new(reader.GetGuid(0), reader.GetInt16(1), reader.GetString(2)));
            return new AnalyticsFilters(libraries, locations);
        }, ct);

    internal Task<ApiResult<object>> ProbeAsync(Guid adminId, bool english, CancellationToken ct) =>
        ReadAsync<object>(adminId, "probe", english, async (transaction, token) =>
        {
            await using var command = new NpgsqlCommand("SELECT true", transaction.Connection, transaction);
            return (await command.ExecuteScalarAsync(token))!;
        }, ct);

    internal Task<ApiResult<AnalyticsDashboard>> DashboardAsync(Guid adminId, AnalyticsQuery query, bool includeHours,
        bool english, CancellationToken ct) =>
        ReadAsync(adminId, "dashboard", english, async (transaction, token) =>
        {
            var scope = await ReadScopeAsync(transaction, query, token);
            var snapshot = await ReadProjectionAsync(transaction, query, null, scope.AsOf, includeHours, token);
            var period = snapshot.Period(query, scope.Today);
            return new AnalyticsDashboard(Metadata(scope.AsOf), scope.Filter, period,
                includeHours ? snapshot.Hours(period.Daily) : []);
        }, ct);

    private sealed record AnalyticsScope(DateTimeOffset AsOf, DateOnly Today, List<AnalyticsLibrary> Libraries,
        AnalyticsFilter Filter);

    private async Task<AnalyticsScope> ReadScopeAsync(NpgsqlTransaction transaction, AnalyticsQuery query,
        CancellationToken ct, string? missingLibraryReason = "LIBRARY_NOT_FOUND")
    {
        // The first business read establishes the snapshot before the clock fixes its cutoff.
        var libraries = await ReadLibrariesAsync(transaction, ct);
        var asOf = Cutoff();
        var today = DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(asOf, BusinessZone).DateTime);
        Validate(query, today);
        var library = libraries.Find(item => item.Id == query.LibraryId);
        if (query.LibraryId is not null && library is null)
            throw new AnalyticsFailure("A0410", missingLibraryReason);

        return new(asOf, today, libraries, new(query.LibraryId, library?.Name, query.Floor, query.Area));
    }

    private DateTimeOffset Cutoff()
    {
        var now = clock.GetUtcNow().ToUniversalTime();
        return now.AddTicks(-(now.Ticks % TimeSpan.TicksPerMicrosecond));
    }

    private AnalyticsMetadata Metadata(DateTimeOffset asOf) =>
        new("online-v1", "2.0", "BUSINESS_DB", BusinessZone.Id, asOf, clock.GetUtcNow());

    private Task<ApiResult<T>> ReadAsync<T>(Guid adminId, string operation, bool english,
        Func<NpgsqlTransaction, CancellationToken, Task<T>> action, CancellationToken ct) where T : class =>
        connection.ReadAsync(operation, english, action, token => RequireAdminAsync(adminId, token), ct);

    private static async Task<AnalyticsProjection> ReadProjectionAsync(NpgsqlTransaction transaction, AnalyticsQuery query,
        AnalyticsQuery? previous, DateTimeOffset asOf, bool includeHours, CancellationToken ct)
    {
        await using var command = new NpgsqlCommand(OnlineSql, transaction.Connection, transaction);
        BindScope(command, query);
        command.Bind("previousFrom", NpgsqlDbType.Date, previous?.From);
        command.Bind("previousTo", NpgsqlDbType.Date, previous?.To);
        command.Bind("grain", NpgsqlDbType.Text, query.Granularity.ToLowerInvariant());
        command.Bind("hours", NpgsqlDbType.Boolean, includeHours);
        command.Bind("asOf", NpgsqlDbType.TimestampTz, asOf);
        return new((string)(await command.ExecuteScalarAsync(ct))!);
    }

    private static async Task<IReadOnlyList<AnalyticsLibrary>> ReadEligibleLibrariesAsync(NpgsqlTransaction transaction,
        List<AnalyticsLibrary> libraries, AnalyticsQuery query, CancellationToken ct)
    {
        if (query.Floor is null && query.Area is null)
            return query.LibraryId is null ? libraries : libraries.Where(library => library.Id == query.LibraryId).ToArray();

        await using var command = new NpgsqlCommand("""
            SELECT DISTINCT library_id FROM seats
            WHERE (@library IS NULL OR library_id = @library)
                AND (@floor IS NULL OR floor = @floor) AND (@area IS NULL OR area::text = @area)
            """, transaction.Connection, transaction);
        BindLocation(command, query);
        var ids = new HashSet<Guid>();
        await using var reader = await command.ExecuteReaderAsync(ct);
        while (await reader.ReadAsync(ct)) ids.Add(reader.GetGuid(0));
        return libraries.Where(library => ids.Contains(library.Id)).ToArray();
    }

    private static void BindScope(NpgsqlCommand command, AnalyticsQuery query)
    {
        command.Bind("from", NpgsqlDbType.Date, query.From);
        command.Bind("to", NpgsqlDbType.Date, query.To);
        BindLocation(command, query);
    }

    private static void BindLocation(NpgsqlCommand command, AnalyticsQuery query)
    {
        command.Bind("library", NpgsqlDbType.Uuid, query.LibraryId);
        command.Bind("floor", NpgsqlDbType.Integer, query.Floor);
        command.Bind("area", NpgsqlDbType.Text, query.Area);
    }

    internal async Task RequireAdminAsync(Guid id, CancellationToken ct)
    {
        var account = await accounts.FindAsync(id, ct);
        if (account is null) throw new AnalyticsFailure("A0410", null);
        if (account.LoginError(clock.GetUtcNow()) is { } error) throw new AnalyticsFailure(error, null);
        if (account.Profile.Role != "ADMIN") throw new AnalyticsFailure("A0301", null);
    }

    private static void Validate(AnalyticsQuery query, DateOnly today)
    {
        var span = query.To.DayNumber - query.From.DayNumber;
        if (span is < 0 or >= 366 || query.Floor is < short.MinValue or > short.MaxValue ||
            query.Area is not (null or "QUIET" or "DISCUSSION" or "COMPUTER"))
            throw new AnalyticsFailure("A0400", "ANALYTICS_INVALID_QUERY");
        if (query.To > today) throw new AnalyticsFailure("A0400", "FUTURE_BUSINESS_DATE");
    }

    private static async Task<List<AnalyticsLibrary>> ReadLibrariesAsync(NpgsqlTransaction transaction, CancellationToken ct)
    {
        await using var command = new NpgsqlCommand("SELECT library_id, name FROM libraries ORDER BY name, library_id",
            transaction.Connection, transaction);
        await using var reader = await command.ExecuteReaderAsync(ct);
        var libraries = new List<AnalyticsLibrary>();
        while (await reader.ReadAsync(ct))
            libraries.Add(new(reader.GetGuid(0), reader.GetString(1)));
        return libraries;
    }

    private static string LoadSql(string name)
    {
        using var reader = new StreamReader(typeof(AnalyticsService).Assembly.GetManifestResourceStream($"LibSeat.Analytics.{name}.sql")!);
        return reader.ReadToEnd();
    }
}
