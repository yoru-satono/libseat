using Npgsql;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed class AnalyticsService
{
    private static readonly string OnlineSql = LoadSql();
    internal static readonly TimeZoneInfo BusinessZone = TimeZoneInfo.FindSystemTimeZoneById("Asia/Shanghai");
    private readonly AnalyticsConnection connection;
    private readonly AuthAccounts accounts;
    private readonly TimeProvider clock;

    internal AnalyticsService(AnalyticsConnection connection, AuthAccounts accounts, TimeProvider clock)
    {
        this.connection = connection;
        this.accounts = accounts;
        this.clock = clock;
    }

    internal Task<ApiResult<AnalyticsFilters>> FiltersAsync(Guid adminId, bool english, CancellationToken ct) =>
        connection.ReadAsync("filters", english, async (transaction, token) =>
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
        }, token => RequireAdminAsync(adminId, token), ct);

    internal Task<ApiResult<AnalyticsDashboard>> DashboardAsync(Guid adminId, AnalyticsQuery query, bool includeHours,
        bool english, CancellationToken ct) =>
        connection.ReadAsync("dashboard", english, async (transaction, token) =>
        {
            // The first business read establishes the snapshot before the clock fixes its cutoff.
            var libraries = await ReadLibrariesAsync(transaction, token);
            var now = clock.GetUtcNow().ToUniversalTime();
            var asOf = now.AddTicks(-(now.Ticks % TimeSpan.TicksPerMicrosecond));
            var today = DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(asOf, BusinessZone).DateTime);
            Validate(query, today);
            var library = libraries.Find(item => item.Id == query.LibraryId);
            if (query.LibraryId is not null && library is null)
                throw new AnalyticsFailure("A0410", "LIBRARY_NOT_FOUND");

            await using var command = new NpgsqlCommand(OnlineSql, transaction.Connection, transaction);
            command.Bind("from", NpgsqlDbType.Date, query.From);
            command.Bind("to", NpgsqlDbType.Date, query.To);
            command.Bind("previousFrom", NpgsqlDbType.Date, null);
            command.Bind("previousTo", NpgsqlDbType.Date, null);
            command.Bind("library", NpgsqlDbType.Uuid, query.LibraryId);
            command.Bind("floor", NpgsqlDbType.Integer, query.Floor);
            command.Bind("area", NpgsqlDbType.Text, query.Area);
            command.Bind("grain", NpgsqlDbType.Text, query.Granularity.ToLowerInvariant());
            command.Bind("hours", NpgsqlDbType.Boolean, includeHours);
            command.Bind("asOf", NpgsqlDbType.TimestampTz, asOf);
            var json = (string)(await command.ExecuteScalarAsync(token))!;
            var (period, hours) = AnalyticsProjection.Dashboard(json, query, today, includeHours);
            var filter = new AnalyticsFilter(query.LibraryId, library?.Name, query.Floor, query.Area);
            var metadata = new AnalyticsMetadata("online-v1", "2.0", "BUSINESS_DB", BusinessZone.Id, asOf, clock.GetUtcNow());
            return new AnalyticsDashboard(metadata, filter, period, hours);
        }, token => RequireAdminAsync(adminId, token), ct);

    private async Task RequireAdminAsync(Guid id, CancellationToken ct)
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

    private static string LoadSql()
    {
        using var reader = new StreamReader(typeof(AnalyticsService).Assembly.GetManifestResourceStream("LibSeat.Analytics.OnlineSql")!);
        return reader.ReadToEnd();
    }
}
