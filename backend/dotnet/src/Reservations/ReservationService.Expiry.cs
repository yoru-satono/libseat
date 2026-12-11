using System.Globalization;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed partial class ReservationService
{
    public Task RunExpiryPassAsync(ILogger logger, CancellationToken cancellationToken) => ScanExpiryAsync($"""
        SELECT reservation_id FROM reservations WHERE date <= $1 AND status IN ({OccupyingStates})
            AND ($2 IS NULL OR reservation_id > $2) ORDER BY reservation_id LIMIT 256
        """, NpgsqlDbType.Date, DateOnly.FromDateTime(BusinessTime.ToLocal(clock.GetUtcNow()).DateTime), "reservation", async (id, token) =>
    {
        var result = await MutateAsync(null, id, true, ExpireAsync, token);
        if (result.Code != "00000") logger.LogWarning("Reservation {ReservationId} expiry returned {Code}", id, result.Code);
    }, logger, cancellationToken);

    public Task RunWaitlistExpiryPassAsync(ILogger logger, CancellationToken cancellationToken) => ScanExpiryAsync("""
        SELECT waitlist_id FROM waitlists WHERE expires_at <= $1 AND status IN ('WAITING', 'NOTIFIED')
            AND ($2 IS NULL OR waitlist_id > $2) ORDER BY waitlist_id LIMIT 256
        """, NpgsqlDbType.TimestampTz, clock.GetUtcNow(), "waitlist entry", ExpireWaitlistAsync, logger, cancellationToken);

    private async Task ScanExpiryAsync(string sql, NpgsqlDbType cutoffType, object cutoff, string subject,
        Func<Guid, CancellationToken, Task> expire, ILogger logger, CancellationToken cancellationToken)
    {
        Guid? cursor = null;
        while (true)
        {
            var ids = new List<Guid>();
            await using (var command = dataSource.CreateCommand(sql))
            {
                AddNullable(command, cutoffType, cutoff);
                AddNullable(command, NpgsqlDbType.Uuid, cursor);
                await using var reader = await command.ExecuteReaderAsync(cancellationToken);
                while (await reader.ReadAsync(cancellationToken)) ids.Add(reader.GetGuid(0));
            }

            if (ids.Count == 0) return;

            foreach (var id in ids)
            {
                cancellationToken.ThrowIfCancellationRequested();
                try
                {
                    await expire(id, cancellationToken);
                }
                catch (Exception exception) when (!cancellationToken.IsCancellationRequested)
                {
                    logger.LogError(exception, "Could not process expiry for {Subject} {Id}", subject, id);
                }
            }

            cursor = ids[^1];
        }
    }

    private async Task ExpireWaitlistAsync(Guid id, CancellationToken cancellationToken)
    {
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        await using var transaction = await connection.BeginTransactionAsync(System.Data.IsolationLevel.ReadCommitted, cancellationToken);
        var snapshot = await FindWaitlistAsync(connection, transaction, id, forUpdate: false, cancellationToken);
        if (snapshot is null) return;

        // Expiry has no account write and takes the seat lock before the waitlist row.
        var seat = await LockSeatAsync(connection, transaction, snapshot.Slot.SeatId, cancellationToken);
        if (seat is null) return;
        var entry = await FindWaitlistAsync(connection, transaction, id, forUpdate: true, cancellationToken);
        var now = clock.GetUtcNow();
        if (entry is null || entry.ExpiresAt > now || entry.Status is not ("WAITING" or "NOTIFIED")) return;

        var change = new SeatRelease(connection, transaction, seat, entry.OfferedSlot, now, cancellationToken);
        await TerminateWaitlistAsync(change, id, entry.Status, entry.Status == "NOTIFIED" ? "OFFER_EXPIRED" : "WAIT_EXPIRED");
        await OfferReleasedSlotAsync(change);
        await transaction.CommitAsync(cancellationToken);
    }

    private async Task<ApiResult<ReservationResponse>> ExpireAsync(Mutation change)
    {
        var booking = change.Booking;
        if (booking.Status == "ACTIVE")
        {
            var rules = await LoadRulesAsync(change.Connection, change.Transaction, change.Seat.LibraryId, change.Token);
            if (rules is null) return MissingRules(true);

            if (change.LocalNow > booking.StartsAt.AddMinutes(rules.CheckinLateMinutes) || change.LocalNow >= booking.EndsAt)
            {
                await PersistAsync(change, booking with { Status = "NO_SHOW" });
                var account = change.Account;
                var count = account.NoShowCount + 1;
                var suspendedUntil = account.SuspendedUntil;
                await NotificationService.WriteAsync(change.Connection, change.Transaction, booking.UserId, "NO_SHOW_WARNING", booking.Id,
                    account.Locale, new(), change.Token);
                if (count >= rules.NoShowThreshold)
                {
                    count = 0;
                    suspendedUntil = change.Now.AddDays(rules.SuspendDays);
                    var localUntil = BusinessTime.ToLocal(suspendedUntil.Value);
                    var until = localUntil.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) + "T" +
                        LabelTime(TimeOnly.FromDateTime(localUntil.DateTime)) + localUntil.ToString("zzz", CultureInfo.InvariantCulture);
                    await NotificationService.WriteAsync(change.Connection, change.Transaction, booking.UserId, "ACCOUNT_SUSPENDED", booking.Id,
                        account.Locale,
                        new() { ["until"] = until }, change.Token);
                }

                await using var update = Command(change.Connection, change.Transaction,
                    "UPDATE users SET no_show_count = $2, suspended_until = $3 WHERE user_id = $1", booking.UserId, (short)count);
                AddNullable(update, NpgsqlDbType.TimestampTz, suspendedUntil?.ToUniversalTime());
                await update.ExecuteNonQueryAsync(change.Token);
                await OfferReleasedSlotAsync(change, booking.Slot.Start, booking.Slot.End);
            }
        }
        else if (IsCheckedIn(booking) && change.LocalNow >= booking.EndsAt)
        {
            await PersistAsync(change, booking with { Status = "COMPLETED", CompletedAt = BusinessTime.AtLocal(booking.EndsAt) });
        }

        return ApiResult<ReservationResponse>.Success(null);
    }
}

internal sealed class ReservationExpiryWorker(IServiceScopeFactory scopeFactory, TimeProvider clock, IConfiguration configuration,
    ILogger<ReservationExpiryWorker> logger) : BackgroundService
{
    protected override Task ExecuteAsync(CancellationToken stoppingToken) => Task.WhenAll(
        configuration.GetValue("Reservations:ExpiryEnabled", true)
            ? RunLoopAsync("reservations", TimeSpan.FromMinutes(5), (service, token) => service.RunExpiryPassAsync(logger, token), stoppingToken)
            : Task.CompletedTask,
        configuration.GetValue("Waitlists:ExpiryEnabled", true)
            ? RunLoopAsync("waitlists", TimeSpan.FromMinutes(1), (service, token) => service.RunWaitlistExpiryPassAsync(logger, token), stoppingToken)
            : Task.CompletedTask);

    private async Task RunLoopAsync(string subject, TimeSpan interval, Func<ReservationService, CancellationToken, Task> run,
        CancellationToken stoppingToken)
    {
        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                await using var scope = scopeFactory.CreateAsyncScope();
                var reservations = scope.ServiceProvider.GetRequiredService<ReservationService>();
                await run(reservations, stoppingToken);
            }
            catch (Exception exception) when (!stoppingToken.IsCancellationRequested)
            {
                logger.LogError(exception, "Could not scan expiring {Subject}", subject);
            }

            await Task.Delay(interval, clock, stoppingToken);
        }
    }
}
