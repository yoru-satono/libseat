using System.Globalization;
using NpgsqlTypes;

namespace LibSeat.Api;

public sealed partial class ReservationService
{
    public async Task RunExpiryPassAsync(ILogger logger, CancellationToken cancellationToken)
    {
        var today = DateOnly.FromDateTime(LocalTimeAt(clock.GetUtcNow()));
        Guid? cursor = null;
        while (true)
        {
            var ids = new List<Guid>();
            await using (var command = dataSource.CreateCommand($"""
                SELECT reservation_id FROM reservations WHERE date <= $1 AND status IN ({OccupyingStates})
                    AND ($2 IS NULL OR reservation_id > $2) ORDER BY reservation_id LIMIT 256
                """))
            {
                AddNullable(command, NpgsqlDbType.Date, today);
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
                    var result = await MutateAsync(null, id, true, ExpireAsync, cancellationToken);
                    if (result.Code != "00000") logger.LogWarning("Reservation {ReservationId} expiry returned {Code}", id, result.Code);
                }
                catch (Exception exception) when (!cancellationToken.IsCancellationRequested)
                {
                    logger.LogError(exception, "Could not process expiry for reservation {ReservationId}", id);
                }
            }

            cursor = ids[^1];
        }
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
                var english = account.Locale == "en-US";
                await WriteNotificationAsync(change.Connection, change.Transaction, booking.UserId, "NO_SHOW_WARNING", booking.Id,
                    english ? "Missed reservation" : "爽约提醒",
                    english ? "You did not check in within the allowed window. The reservation was marked as a no-show."
                            : "您的预约未在签到窗口内签到，已标记为爽约。", new(), change.Token);
                if (count >= rules.NoShowThreshold)
                {
                    count = 0;
                    suspendedUntil = change.Now.AddDays(rules.SuspendDays);
                    var localUntil = TimeZoneInfo.ConvertTime(suspendedUntil.Value, BusinessZone);
                    var until = localUntil.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) + "T" +
                        LabelTime(TimeOnly.FromDateTime(localUntil.DateTime)) + localUntil.ToString("zzz", CultureInfo.InvariantCulture);
                    await WriteNotificationAsync(change.Connection, change.Transaction, booking.UserId, "ACCOUNT_SUSPENDED", booking.Id,
                        english ? "Reservation privileges suspended" : "预约权限已暂停",
                        (english ? "Your reservation privileges are suspended due to repeated no-shows until " : "因累计爽约，预约权限暂停至 ") + until,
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
            await PersistAsync(change, booking with { Status = "COMPLETED", CompletedAt = AtBusinessTime(booking.EndsAt) });
        }

        return ApiResult<ReservationResponse>.Success(null);
    }
}

internal sealed class ReservationExpiryWorker(IServiceScopeFactory scopeFactory, TimeProvider clock,
    ILogger<ReservationExpiryWorker> logger) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        while (!stoppingToken.IsCancellationRequested)
        {
            try
            {
                await using var scope = scopeFactory.CreateAsyncScope();
                var reservations = scope.ServiceProvider.GetRequiredService<ReservationService>();
                await reservations.RunExpiryPassAsync(logger, stoppingToken);
            }
            catch (Exception exception) when (!stoppingToken.IsCancellationRequested)
            {
                logger.LogError(exception, "Could not scan expiring reservations");
            }

            await Task.Delay(TimeSpan.FromMinutes(5), clock, stoppingToken);
        }
    }
}
