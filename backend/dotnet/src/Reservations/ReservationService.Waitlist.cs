using System.Globalization;
using Npgsql;

namespace LibSeat.Api;

public sealed partial class ReservationService
{
    private sealed record WaitingEntry(Guid Id, Guid UserId, TimeOnly Start, TimeOnly End, Account Account);
    private sealed record SeatRelease(NpgsqlConnection Connection, NpgsqlTransaction Transaction,
        Seat Seat, ReservationSlot Slot, DateTimeOffset Now, CancellationToken Token);

    private Task OfferReleasedSlotAsync(Mutation change, TimeOnly releasedStart, TimeOnly releasedEnd) =>
        OfferReleasedSlotAsync(new SeatRelease(change.Connection, change.Transaction, change.Seat,
            change.Booking.Slot with { Start = releasedStart, End = releasedEnd }, change.Now, change.Token));

    private async Task OfferReleasedSlotAsync(SeatRelease change)
    {
        var slot = change.Slot;
        var releasedStart = slot.Start;
        var releasedEnd = slot.End;
        if (releasedStart >= releasedEnd) return;

        // The caller holds the seat lock and has already applied the reservation state changes.
        await using var openOffer = Command(change.Connection, change.Transaction, """
            SELECT EXISTS (SELECT 1 FROM waitlists WHERE seat_id = $1 AND date = $2 AND status = 'NOTIFIED'
                AND expires_at > $3 AND offered_start_time < $5 AND offered_end_time > $4)
            """, slot.SeatId, slot.Date, change.Now, releasedStart, releasedEnd);
        if ((bool)(await openOffer.ExecuteScalarAsync(change.Token))!) return;

        var queue = new List<WaitingEntry>();
        await using var candidates = Command(change.Connection, change.Transaction, """
            SELECT w.waitlist_id, w.user_id, w.start_time, w.end_time, u.status::text,
                   u.locked_until, u.suspended_until, u.preferred_locale
            FROM waitlists w JOIN users u ON u.user_id = w.user_id
            WHERE w.seat_id = $1 AND w.date = $2 AND w.status = 'WAITING' AND w.start_time < $4 AND w.end_time > $3
            ORDER BY w.created_at, w.waitlist_id
            """, slot.SeatId, slot.Date, releasedStart, releasedEnd);
        await using (var reader = await candidates.ExecuteReaderAsync(change.Token))
        {
            while (await reader.ReadAsync(change.Token))
            {
                queue.Add(new(reader.GetGuid(0), reader.GetGuid(1), reader.GetFieldValue<TimeOnly>(2), reader.GetFieldValue<TimeOnly>(3),
                    new Account(reader.GetString(4), ReadTime(reader, 5), ReadTime(reader, 6),
                        reader.IsDBNull(7) ? null : reader.GetString(7), 0)));
            }
        }

        if (queue.Count == 0) return;
        var rules = await LoadRulesAsync(change.Connection, change.Transaction, change.Seat.LibraryId, change.Token)
            ?? throw new InvalidOperationException("Reservation rules are not configured.");
        var conflicts = new List<(TimeOnly Start, TimeOnly End)>();
        await using var occupied = Command(change.Connection, change.Transaction, $"""
            SELECT start_time, end_time FROM reservations WHERE seat_id = $1 AND date = $2
                AND start_time < $4 AND end_time > $3 AND status IN ({OccupyingStates}) ORDER BY start_time
            """, slot.SeatId, slot.Date, releasedStart, releasedEnd);
        await using (var reader = await occupied.ExecuteReaderAsync(change.Token))
        {
            while (await reader.ReadAsync(change.Token))
                conflicts.Add((reader.GetFieldValue<TimeOnly>(0), reader.GetFieldValue<TimeOnly>(1)));
        }

        var earliest = RoundUpMinute(BusinessTime.ToLocal(change.Now).DateTime);
        foreach (var waiting in queue)
        {
            if (AllocationError(waiting.Account, change.Now) is not null)
            {
                await TerminateWaitlistAsync(change, waiting.Id, "WAITING", "INELIGIBLE");
                continue;
            }

            var from = slot.Date.ToDateTime(waiting.Start > releasedStart ? waiting.Start : releasedStart);
            if (from < earliest) from = earliest;
            var stop = slot.Date.ToDateTime(waiting.End < releasedEnd ? waiting.End : releasedEnd);
            var offerEnd = stop;
            foreach (var conflict in conflicts)
            {
                var conflictStart = slot.Date.ToDateTime(conflict.Start);
                var conflictEnd = slot.Date.ToDateTime(conflict.End);
                if (conflictEnd <= from) continue;
                if ((conflictStart - from).TotalMinutes >= rules.MinimumMinutes)
                {
                    if (conflictStart < offerEnd) offerEnd = conflictStart;
                    break;
                }

                from = conflictEnd;
            }

            if ((offerEnd - from).TotalMinutes < rules.MinimumMinutes) continue;
            var deadline = BusinessTime.AtLocal(offerEnd.AddMinutes(-rules.MinimumMinutes)).ToUniversalTime();
            if (deadline <= change.Now) continue;

            var fiveMinutes = change.Now.AddMinutes(5);
            await NotifyWaitlistAsync(change, waiting, TimeOnly.FromDateTime(from), TimeOnly.FromDateTime(offerEnd),
                deadline < fiveMinutes ? deadline : fiveMinutes);
            return;
        }
    }

    private static DateTime RoundUpMinute(DateTime local)
    {
        var remainder = local.Ticks % TimeSpan.TicksPerMinute;
        return remainder == 0 ? local : local.AddTicks(TimeSpan.TicksPerMinute - remainder);
    }

    private static async Task TerminateWaitlistAsync(SeatRelease change, Guid waitlistId, string status, string reason)
    {
        await using var command = Command(change.Connection, change.Transaction, """
            WITH updated AS (
                UPDATE waitlists SET status = 'EXPIRED' WHERE waitlist_id = $1
                RETURNING waitlist_id, offered_start_time, offered_end_time, notified_at, expires_at
            )
            INSERT INTO waitlist_events (waitlist_id, occurred_at, from_status, to_status, event_type, terminal_reason,
                offered_start_time, offered_end_time, notification_deadline)
            SELECT waitlist_id, $2, $3, 'EXPIRED', 'TERMINATED', $4, offered_start_time, offered_end_time,
                CASE WHEN notified_at IS NOT NULL THEN expires_at END FROM updated
            """, waitlistId, change.Now, status, reason);
        await command.ExecuteNonQueryAsync(change.Token);
    }

    private static async Task NotifyWaitlistAsync(SeatRelease change, WaitingEntry waiting, TimeOnly start, TimeOnly end,
        DateTimeOffset expiresAt)
    {
        await using var command = Command(change.Connection, change.Transaction, """
            WITH updated AS (
                UPDATE waitlists SET status = 'NOTIFIED', notified_at = $2, offered_start_time = $3,
                    offered_end_time = $4, expires_at = $5 WHERE waitlist_id = $1 RETURNING waitlist_id
            )
            INSERT INTO waitlist_events (waitlist_id, occurred_at, from_status, to_status, event_type,
                offered_start_time, offered_end_time, notification_deadline)
            SELECT waitlist_id, $2, 'WAITING', 'NOTIFIED', 'NOTIFIED', $3, $4, $5 FROM updated
            """, waiting.Id, change.Now, start, end, expiresAt);
        await command.ExecuteNonQueryAsync(change.Token);

        var number = change.Seat.Number;
        var date = change.Slot.Date.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
        var startLabel = LabelTime(start);
        var endLabel = LabelTime(end);
        await NotificationService.WriteAsync(change.Connection, change.Transaction, waiting.UserId, "WAITLIST_AVAILABLE", waiting.Id,
            waiting.Account.Locale, new() { ["seat"] = number, ["date"] = date, ["start"] = startLabel, ["end"] = endLabel }, change.Token);
    }
}
