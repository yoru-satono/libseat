using LibSeat.Api;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.Extensions.Options;
using Npgsql;

var password = Environment.GetEnvironmentVariable("LIBSEAT_CONTRACT_DB_PASSWORD")
    ?? throw new InvalidOperationException("Set LIBSEAT_CONTRACT_DB_PASSWORD for the fixed-clock test database.");
var connectionString = new NpgsqlConnectionStringBuilder
{
    Host = "127.0.0.1", Port = 15443, Database = "libseat", Username = "libseat", Password = password
};
await using var database = NpgsqlDataSource.Create(connectionString.ConnectionString);
var ct = CancellationToken.None;
var day = new DateOnly(2030, 6, 10);
var clock = new ManualClock(At(9, 30));
var reservations = new ReservationService(database, clock);
var library = Guid.NewGuid();
await ExecuteAsync("INSERT INTO libraries(library_id,name) VALUES ($1, 'Fixed Clock Library')", library);

var owner = await UserAsync();
var seat = await SeatAsync("Clock Boundaries");
var onTime = await BookingAsync(owner, seat, new(10, 0), new(11, 0), "ACTIVE");
Code(await reservations.CancelAsync(owner, onTime, null, true, ct), "00000", "cancel at exactly 30 minutes");
var tooLate = await BookingAsync(owner, seat, new(10, 0), new(11, 0), "ACTIVE");
clock.Now = At(9, 30).AddTicks(10);
Code(await reservations.CancelAsync(owner, tooLate, null, true, ct), "B0301", "cancel just beyond cutoff");

clock.Now = At(9, 50).AddTicks(-10);
Code(await reservations.CheckinAsync(owner, tooLate, Qr(seat), true, ct), "B0400", "check-in just before opening");
clock.Now = At(9, 50);
Code(await reservations.CheckinAsync(owner, tooLate, Qr(seat), true, ct), "00000", "check-in at opening");
var lateCheckin = await BookingAsync(owner, seat, new(10, 0), new(11, 0), "ACTIVE");
clock.Now = At(10, 15);
Code(await reservations.CheckinAsync(owner, lateCheckin, Qr(seat), true, ct), "00000", "check-in at inclusive late boundary");
var ended = await BookingAsync(owner, seat, new(10, 0), new(10, 15), "ACTIVE");
Code(await reservations.CheckinAsync(owner, ended, Qr(seat), true, ct), "B0400", "check-in at reservation end");

var chainOwner = await UserAsync();
var chainSeat = await SeatAsync("Clock Renewal");
var root = await BookingAsync(chainOwner, chainSeat, new(9, 0), new(10, 0), "CHECKED_IN");
clock.Now = At(10, 0);
Code(await reservations.RenewAsync(chainOwner, root, new(10, 30), true, ct), "B0501", "renew at exclusive closing");
clock.Now = At(9, 45).AddTicks(-10);
Code(await reservations.RenewAsync(chainOwner, root, new(10, 30), true, ct), "B0501", "renew just before opening");
clock.Now = At(9, 45);
var renewed = await reservations.RenewAsync(chainOwner, root, new(10, 30), true, ct);
Code(renewed, "00000", "renew at inclusive opening");
var child = renewed.Data!;
Check(child.ParentId == root && child.StartTime == new TimeOnly(10, 0) && child.Status == "CHECKED_IN", "renewal child");
Code(await reservations.RenewAsync(chainOwner, root, new(11, 0), true, ct), "B0501", "second occupying child");
Code(await reservations.CheckoutAsync(chainOwner, child.Id, true, ct), "B0700", "checkout future child");
clock.Now = At(9, 50);
var finished = await reservations.CheckoutAsync(chainOwner, root, true, ct);
Code(finished, "00000", "checkout root");
Check(finished.Data?.CompletedAt == clock.Now, "early checkout uses actual time");
Check((await reservations.CheckoutAsync(chainOwner, root, true, ct)).Data?.CompletedAt == clock.Now, "checkout idempotence");
var unused = (await reservations.GetAsync(chainOwner, child.Id, true, ct)).Data!;
Check(unused.Status == "CANCELLED" && unused.CancelReasonType == "CHECKOUT_UNUSED_RENEWAL", "unused renewal canceled");

var longOwner = await UserAsync();
var longRoot = await BookingAsync(longOwner, await SeatAsync("Clock Chain Limit"), new(6, 0), new(10, 0), "CHECKED_IN");
var tooLong = await reservations.RenewAsync(longOwner, longRoot, new(10, 30), true, ct);
Code(tooLong, "B0202", "entire renewal chain length");
Check(tooLong.Reason == "RENEWAL_CHAIN_TOO_LONG", "renewal chain error reason");

await ExecuteAsync("INSERT INTO system_rules (library_id, daily_max_hours) VALUES ($1, 1)", library);
Code(await reservations.CreateAsync(chainOwner, new(chainSeat, day, new(12, 0), new(12, 30)), true, ct), "B0210", "daily quota uses actual time");
await ExecuteAsync("UPDATE system_rules SET daily_max_hours = 2, no_show_threshold = 1 WHERE library_id = $1", library);
Code(await reservations.CreateAsync(chainOwner, new(chainSeat, day, new(12, 0), new(13, 10)), true, ct), "00000", "released quota can be rebooked");

var missedOwner = await UserAsync();
var missedSeat = await SeatAsync("Clock Expiry");
var due = await BookingAsync(missedOwner, missedSeat, new(10, 0), new(11, 0), "ACTIVE");
var checkedIn = await BookingAsync(missedOwner, missedSeat, new(9, 0), new(10, 0), "IN_USE");
clock.Now = At(10, 15);
await reservations.RunExpiryPassAsync(NullLogger.Instance, ct);
Check(await StatusAsync(due) == "ACTIVE", "expiry preserves inclusive late boundary");
clock.Now = At(10, 15).AddTicks(10);
await Task.WhenAll(reservations.RunExpiryPassAsync(NullLogger.Instance, ct), reservations.RunExpiryPassAsync(NullLogger.Instance, ct));
await reservations.RunExpiryPassAsync(NullLogger.Instance, ct);
Check(await StatusAsync(due) == "NO_SHOW" && await StatusAsync(checkedIn) == "COMPLETED", "expiry transitions");
Check((await reservations.GetAsync(missedOwner, checkedIn, true, ct)).Data?.CompletedAt == At(10, 0), "expiry uses original end");
Check((bool)(await ExecuteAsync("""
    SELECT count(*) = 2 AND count(*) FILTER (WHERE type = 'NO_SHOW_WARNING') = 1
        AND count(*) FILTER (WHERE type = 'ACCOUNT_SUSPENDED') = 1 FROM notifications WHERE related_id = $1
    """, due))!,
    "expiry emits exactly one no-show and one suspension notification");
Check((bool)(await ExecuteAsync("""
    SELECT status = 'ACTIVE' AND no_show_count = 0 AND suspended_until = $2 FROM users WHERE user_id = $1
    """, missedOwner, clock.Now.AddDays(7)))!, "expiry suspends once and resets the counter");
Console.WriteLine("Fixed-clock reservation boundaries, renewals, checkout quota, and repeated expiry passed.");

var waitingOwner = await UserAsync();
var waitingSeat = await SeatAsync("Waitlist Boundary");
clock.Now = At(10, 0);
var waiting = await reservations.JoinWaitlistAsync(waitingOwner, new(waitingSeat, day, new(11, 30), new(12, 0)), true, ct);
Check(waiting.Data?.ExpiresAt == At(11, 30), "waiting deadline is one minimum duration before the end");
var waitingId = waiting.Data!.Id;
clock.Now = At(11, 30).AddTicks(-10);
await reservations.RunWaitlistExpiryPassAsync(NullLogger.Instance, ct);
Check(await WaitlistStatusAsync(waitingId) == "WAITING", "waiting remains active before deadline");
clock.Now = At(11, 30);
await reservations.RunWaitlistExpiryPassAsync(NullLogger.Instance, ct);
await reservations.RunWaitlistExpiryPassAsync(NullLogger.Instance, ct);
Check(await WaitlistStatusAsync(waitingId) == "EXPIRED", "waiting expires at the deadline");
Check(await WaitlistTerminalAsync(waitingId) == "WAIT_EXPIRED", "waiting expiry event");

var offerSeat = await SeatAsync("Waitlist Expiry");
var offerOwner = await UserAsync();
var nextOwner = await UserAsync();
var holding = await BookingAsync(owner, offerSeat, new(14, 0), new(15, 0), "ACTIVE");
var request = new ReservationSlot(offerSeat, day, new(14, 0), new(15, 0));
var firstOffer = (await reservations.JoinWaitlistAsync(offerOwner, request, true, ct)).Data!.Id;
var nextOffer = (await reservations.JoinWaitlistAsync(nextOwner, request, true, ct)).Data!.Id;
await ExecuteAsync("UPDATE waitlists SET created_at = created_at - interval '1 second' WHERE waitlist_id = $1", firstOffer);
Code(await reservations.CancelAsync(owner, holding, null, true, ct), "00000", "release to first waiter");
Check(await WaitlistStatusAsync(firstOffer) == "NOTIFIED" && await WaitlistStatusAsync(nextOffer) == "WAITING", "single live offer");

clock.Now = clock.Now.AddMinutes(5);
Code(await reservations.ConfirmWaitlistAsync(offerOwner, firstOffer, true, ct), "A0400", "confirm at exclusive offer deadline");
await Task.WhenAll(reservations.RunWaitlistExpiryPassAsync(NullLogger.Instance, ct), reservations.RunWaitlistExpiryPassAsync(NullLogger.Instance, ct));
await reservations.RunWaitlistExpiryPassAsync(NullLogger.Instance, ct);
Check(await WaitlistStatusAsync(firstOffer) == "EXPIRED" && await WaitlistTerminalAsync(firstOffer) == "OFFER_EXPIRED", "offer expiry event");
Check(await WaitlistStatusAsync(nextOffer) == "NOTIFIED", "expired offer passes to next waiter");
Check((long)(await ExecuteAsync("SELECT count(*) FROM notifications WHERE related_id = $1 AND type = 'WAITLIST_AVAILABLE'", nextOffer))! == 1,
    "concurrent and repeated expiry notify the next waiter once");

var roundingSeat = await SeatAsync("Waitlist Round Start");
var roundingOwner = await UserAsync();
var roundedOffer = (Guid)(await ExecuteAsync("""
    INSERT INTO waitlists (user_id, seat_id, date, start_time, end_time, status, notified_at, expires_at, offered_start_time, offered_end_time)
    VALUES ($1, $2, $3, '09:00', '11:00', 'NOTIFIED', $4, $5, '09:00', '11:00') RETURNING waitlist_id
    """, roundingOwner, roundingSeat, day, At(9, 29), At(9, 34)))!;
clock.Now = At(9, 30).AddTicks(10);
var rounded = await reservations.ConfirmWaitlistAsync(roundingOwner, roundedOffer, true, ct);
Code(rounded, "00000", "confirm an offer whose start has elapsed");
Check(rounded.Data?.StartTime == new TimeOnly(9, 31), "offer start rounds up to a whole minute");
Check((string?)(await ExecuteAsync("SELECT conversion_source FROM waitlist_events WHERE waitlist_id = $1", roundedOffer)) == "WAITLIST_CONFIRM",
    "confirmation records the conversion source");
Console.WriteLine("Fixed-clock waitlist deadlines, offer succession, and elapsed offer starts passed.");

var mail = new AccountMail(Options.Create(new MailOptions { Host = "127.0.0.1", Port = 1, StartTls = false }),
    NullLogger<AccountMail>.Instance);
var accounts = new AccountWorkflow(database, mail, clock);
clock.Now = At(3, 0);
Check(EmailTokenCleanupWorker.NextRun(clock.GetUtcNow().AddTicks(-10)) == clock.Now, "cleanup scheduled at Shanghai 03:00");
Check(EmailTokenCleanupWorker.NextRun(clock.GetUtcNow()) == clock.Now.AddDays(1), "next daily cleanup");
var mailOwner = await UserAsync();
var expired = await EmailTokenAsync(mailOwner, clock.Now.AddTicks(-10), used: false);
var boundary = await EmailTokenAsync(mailOwner, clock.Now, used: false);
var alreadyUsed = await EmailTokenAsync(mailOwner, clock.Now.AddDays(-1), used: true);
var future = await EmailTokenAsync(mailOwner, clock.Now.AddHours(1), used: false);
Code(await accounts.ConsumeAsync(expired, EmailTokenType.ACTIVATION, null, true, ct), "A0201", "email token just expired");
await EmailTokenCleanupWorker.DeleteExpiredAsync(database, clock.GetUtcNow(), ct);
Check(!await EmailTokenExistsAsync(expired), "expired unused token removed");
Check(await EmailTokenExistsAsync(boundary) && await EmailTokenExistsAsync(alreadyUsed) && await EmailTokenExistsAsync(future),
    "cleanup retains exact expiry, used and future tokens");
Code(await accounts.ConsumeAsync(boundary, EmailTokenType.ACTIVATION, null, true, ct), "00000", "token valid at exact expiry");
Code(await accounts.ConsumeAsync(boundary, EmailTokenType.ACTIVATION, null, true, ct), "A0202", "consumed token rejected");

var rollbackNumber = Guid.NewGuid().ToString("N")[..20];
var rollbackEmail = $"{rollbackNumber}@example.test";
Code(await accounts.RegisterAsync(new(rollbackNumber, "SMTP Rollback", "testPassword1", rollbackEmail, null, null),
    true, ct), "C0001", "registration SMTP failure");
Check(!(bool)(await ExecuteAsync("SELECT EXISTS (SELECT 1 FROM users WHERE user_no = $1)", rollbackNumber))!,
    "registration rolls back account on SMTP failure");

var registeredEmail = (string)(await ExecuteAsync("SELECT email FROM users WHERE user_id = $1", mailOwner))!;
Code(await accounts.RequestResetAsync(registeredEmail, true, ct), "00000", "SMTP outage conceals known address");
Code(await accounts.RequestResetAsync(rollbackEmail, true, ct), "00000", "SMTP outage conceals unknown address");
Check(!(bool)(await ExecuteAsync("""
    SELECT EXISTS (SELECT 1 FROM email_tokens WHERE user_id = $1 AND type = 'PASSWORD_RESET')
    """, mailOwner))!, "password reset rolls back token on SMTP failure");

var pendingEmail = $"pending-{rollbackEmail}";
await ExecuteAsync("UPDATE users SET pending_email = $2 WHERE user_id = $1", mailOwner, pendingEmail);
var pendingToken = await EmailTokenAsync(mailOwner, clock.Now.AddHours(1), used: false, pendingEmail);
Code(await accounts.UpdateProfileAsync(mailOwner, new(rollbackEmail, "12345", "en-US", null, null), true, ct),
    "C0001", "profile SMTP failure");
Check((bool)(await ExecuteAsync("""
    SELECT pending_email = $2 AND phone IS NULL AND preferred_locale IS NULL FROM users WHERE user_id = $1
    """, mailOwner, pendingEmail))!, "profile and pending address roll back on SMTP failure");
Check((bool)(await ExecuteAsync("""
    SELECT count(*) = 1 AND bool_and(token = $2::bpchar AND used_at IS NULL) FROM email_tokens
    WHERE user_id = $1 AND type = 'EMAIL_CHANGE'
    """, mailOwner, pendingToken))!, "profile rollback preserves previous confirmation token");
Console.WriteLine("Fixed-clock email token expiry, cleanup, and SMTP rollback passed.");

async Task<string> EmailTokenAsync(Guid id, DateTimeOffset expiresAt, bool used, string? targetEmail = null)
{
    var token = Guid.NewGuid().ToString("N") + Guid.NewGuid().ToString("N");
    if (targetEmail is null)
        await ExecuteAsync("""
            INSERT INTO email_tokens (user_id, token, type, expires_at, used_at)
            VALUES ($1, $2, 'ACTIVATION', $3, CASE WHEN $4 THEN $3 ELSE NULL END)
            """, id, token, expiresAt.ToUniversalTime(), used);
    else
        await ExecuteAsync("""
            INSERT INTO email_tokens (user_id, token, type, expires_at, target_email)
            VALUES ($1, $2, 'EMAIL_CHANGE', $3, $4)
            """, id, token, expiresAt.ToUniversalTime(), targetEmail);
    return token;
}

async Task<bool> EmailTokenExistsAsync(string token) =>
    (bool)(await ExecuteAsync("SELECT EXISTS (SELECT 1 FROM email_tokens WHERE token = $1::bpchar)", token))!;

DateTimeOffset At(int hour, int minute) => new(day.ToDateTime(new TimeOnly(hour, minute)), TimeSpan.FromHours(8));

async Task<object?> ExecuteAsync(string sql, params object[] values)
{
    await using var command = database.CreateCommand(sql);
    foreach (var value in values) command.Parameters.Add(new NpgsqlParameter
    {
        Value = value is DateTimeOffset at ? at.ToUniversalTime() : value
    });
    return await command.ExecuteScalarAsync(ct);
}

async Task<Guid> UserAsync()
{
    var name = Guid.NewGuid().ToString("N");
    return (Guid)(await ExecuteAsync("""
        INSERT INTO users (user_no, real_name, password_hash, email, status)
        VALUES ($1, 'Fixed Clock Test', 'unused', $2, 'ACTIVE') RETURNING user_id
        """, name[..20], $"{name}@example.test"))!;
}

async Task<Guid> SeatAsync(string number)
{
    var id = Guid.NewGuid();
    await ExecuteAsync("INSERT INTO seats (seat_id, library_id, seat_no, floor, area, qr_token) VALUES ($1, $2, $3, 1, 'QUIET', $4)",
        id, library, number, Qr(id));
    return id;
}

async Task<Guid> BookingAsync(Guid user, Guid bookedSeat, TimeOnly start, TimeOnly end, string status) =>
    (Guid)(await ExecuteAsync("""
        INSERT INTO reservations (user_id, seat_id, date, start_time, end_time, status)
        VALUES ($1, $2, $3, $4, $5, CAST($6 AS reservation_status)) RETURNING reservation_id
        """, user, bookedSeat, day, start, end, status))!;

async Task<string> StatusAsync(Guid id) =>
    (string)(await ExecuteAsync("SELECT status::text FROM reservations WHERE reservation_id = $1", id))!;

async Task<string> WaitlistStatusAsync(Guid id) =>
    (string)(await ExecuteAsync("SELECT status::text FROM waitlists WHERE waitlist_id = $1", id))!;

async Task<string> WaitlistTerminalAsync(Guid id) =>
    (string)(await ExecuteAsync("SELECT terminal_reason FROM waitlist_events WHERE waitlist_id = $1 AND event_type = 'TERMINATED'", id))!;

static string Qr(Guid id) => id.ToString("N").PadRight(64, '0');

static void Code<T>(ApiResult<T> result, string expected, string scenario) where T : class =>
    Check(result.Code == expected, $"{scenario}: expected {expected}, got {result.Code} ({result.Message})");

static void Check(bool success, string scenario)
{
    if (!success) throw new InvalidOperationException(scenario);
}

sealed class ManualClock(DateTimeOffset now) : TimeProvider
{
    public DateTimeOffset Now { get; set; } = now;
    public override DateTimeOffset GetUtcNow() => Now.ToUniversalTime();
}
