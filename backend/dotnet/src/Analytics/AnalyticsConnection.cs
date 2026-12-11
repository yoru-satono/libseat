using System.Diagnostics;
using System.Diagnostics.Metrics;
using Npgsql;

namespace LibSeat.Api;

internal sealed class AnalyticsConnection : IAsyncDisposable
{
    private static readonly Meter Meter = new("LibSeat.Analytics");
    private static readonly Counter<long> Requests = Meter.CreateCounter<long>("libseat.analytics.requests");
    private static readonly Histogram<double> Duration = Meter.CreateHistogram<double>("libseat.analytics.duration", "ms");
    private readonly NpgsqlDataSource? source;
    private readonly SemaphoreSlim admission = new(5, 5);
    private readonly SemaphoreSlim connections = new(2, 2);
    private readonly ILogger<AnalyticsConnection> logger;
    internal bool Enabled => source is not null;

    internal AnalyticsConnection(string? connectionString, ILogger<AnalyticsConnection> logger)
    {
        this.logger = logger;
        if (connectionString is null) return;
        var settings = new NpgsqlConnectionStringBuilder(connectionString)
        {
            Pooling = true, MinPoolSize = 0, MaxPoolSize = 2, Timeout = 1, CommandTimeout = 5,
            ApplicationName = "libseat-online-analytics", NoResetOnClose = false,
            Multiplexing = false, Enlist = false, MaxAutoPrepare = 0
        };
        source = NpgsqlDataSource.Create(settings.ConnectionString);
    }

    internal static string? GetConnectionString(IConfiguration configuration, string businessConnectionString)
    {
        if (!configuration.GetValue<bool>("Analytics:Enabled")) return null;
        var value = configuration.GetConnectionString("Analytics");
        if (string.IsNullOrWhiteSpace(value))
            throw new InvalidOperationException("Set ConnectionStrings__Analytics when Analytics__Enabled is true.");
        var settings = new NpgsqlConnectionStringBuilder(value);
        var business = new NpgsqlConnectionStringBuilder(businessConnectionString);
        if (string.IsNullOrWhiteSpace(settings.Host))
            throw new InvalidOperationException("Set Host in ConnectionStrings__Analytics.");
        if (string.IsNullOrWhiteSpace(settings.Username) || settings.Username == business.Username)
            throw new InvalidOperationException("Configure a dedicated analytics database login.");
        return value;
    }

    internal async Task<ApiResult<T>> ReadAsync<T>(string operation, bool english,
        Func<NpgsqlTransaction, CancellationToken, Task<T>> read, Func<CancellationToken, Task> authorize, CancellationToken ct)
        where T : class
    {
        var started = Stopwatch.GetTimestamp();
        string outcome = "cancelled", reason = "NONE";
        try
        {
            await authorize(ct);
            if (source is null) throw AnalyticsFailure.Unavailable("ANALYTICS_DISABLED");
            if (!admission.Wait(0, ct)) throw AnalyticsFailure.Unavailable("ANALYTICS_BUSY");
            T data;
            try
            {
                data = await ReadSnapshotAsync(source, read, ct);
                // Recheck the current business account after releasing the read transaction and connection.
                await authorize(ct);
            }
            finally
            {
                admission.Release();
            }

            outcome = "success";
            return ApiResult<T>.Success(data);
        }
        catch (AnalyticsFailure error)
        {
            reason = error.Reason ?? error.Code;
            outcome = reason switch
            {
                "ANALYTICS_BUSY" => "busy",
                "ANALYTICS_TIMEOUT" => "timeout",
                "ANALYTICS_UNAVAILABLE" => "unavailable",
                _ => "rejected"
            };
            if (outcome is "busy" or "timeout")
                logger.LogWarning("Analytics {Operation} returned {Reason}", operation, reason);
            return error.Result<T>(english);
        }
        catch (NpgsqlException error) when (!ct.IsCancellationRequested)
        {
            outcome = "unavailable";
            reason = "ANALYTICS_UNAVAILABLE";
            logger.LogWarning("Analytics {Operation} database failure ({SqlState})", operation, error.SqlState);
            return AnalyticsFailure.Unavailable(reason).Result<T>(english);
        }
        finally
        {
            var tags = new TagList { { "operation", operation }, { "outcome", outcome }, { "reason", reason } };
            Requests.Add(1, tags);
            Duration.Record(Stopwatch.GetElapsedTime(started).TotalMilliseconds, tags);
        }
    }

    private async Task<T> ReadSnapshotAsync<T>(NpgsqlDataSource analyticsSource,
        Func<NpgsqlTransaction, CancellationToken, Task<T>> read, CancellationToken ct)
    {
        if (!await connections.WaitAsync(TimeSpan.FromSeconds(1), ct))
            throw AnalyticsFailure.Unavailable("ANALYTICS_BUSY");
        try
        {
            await using var connection = await analyticsSource.OpenConnectionAsync(ct);
            using var budget = CancellationTokenSource.CreateLinkedTokenSource(ct);
            budget.CancelAfter(TimeSpan.FromSeconds(5));
            var token = budget.Token;
            try
            {
                await using var transaction = await connection.BeginTransactionAsync(System.Data.IsolationLevel.RepeatableRead, token);
                await using (var setup = new NpgsqlCommand("""
                    SET TRANSACTION READ ONLY;
                    SET LOCAL statement_timeout = '5s';
                    SET LOCAL jit = off;
                    SET LOCAL plan_cache_mode = force_custom_plan;
                    SET LOCAL work_mem = '32MB';
                    SET LOCAL recursive_worktable_factor = 1;
                    """, connection, transaction))
                {
                    await setup.ExecuteNonQueryAsync(token);
                }
                var data = await read(transaction, token);
                await transaction.CommitAsync(token);
                return data;
            }
            catch (PostgresException error) when (error.SqlState == PostgresErrorCodes.NumericValueOutOfRange && !ct.IsCancellationRequested)
            {
                throw AnalyticsFailure.Unavailable("ANALYTICS_NUMERIC_OVERFLOW");
            }
            catch (OperationCanceledException) when (budget.IsCancellationRequested && !ct.IsCancellationRequested)
            {
                throw AnalyticsFailure.Unavailable("ANALYTICS_TIMEOUT");
            }
            catch (NpgsqlException error) when (!ct.IsCancellationRequested &&
                (budget.IsCancellationRequested || error.SqlState == PostgresErrorCodes.QueryCanceled || error.InnerException is TimeoutException))
            {
                throw AnalyticsFailure.Unavailable("ANALYTICS_TIMEOUT");
            }
        }
        finally
        {
            connections.Release();
        }
    }

    public async ValueTask DisposeAsync()
    {
        if (source is not null) await source.DisposeAsync();
        connections.Dispose();
        admission.Dispose();
    }
}
