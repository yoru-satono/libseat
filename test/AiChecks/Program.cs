using LibSeat.Api;
using Microsoft.Extensions.Configuration;

if (args is ["--embedding-probe"])
{
    await KnowledgeChecks.ProbeAsync();
    return;
}

KnowledgeChecks.Catalog();
if (Environment.GetEnvironmentVariable("LIBSEAT_KNOWLEDGE_CHECKS") == "true")
    await KnowledgeChecks.PublishAsync();

var ties = Enumerable.Range(1, 14).ToArray();
var trend = new
{
    kind = "TREND",
    period = new { daily = ties },
    facts = new[] { new { id = "MAXIMUM", dates = ties, spans = ties, samples = ties } }
};
var compact = AiAnalyticsTools.ForModel(trend)!;
var fact = compact["facts"]![0]!;
Check(compact["period"] is null && fact["id"]!.GetValue<string>() == "MAXIMUM", "analytics compact trend");
foreach (var field in new[] { "dates", "spans", "samples" })
    Check(fact[field]!.AsArray().Count == 10 && fact[field + "Total"]!.GetValue<int>() == ties.Length
        && fact[field + "Truncated"]!.GetValue<bool>(), "analytics truncates long tie lists with metadata");

var clock = new ManualClock(new DateTimeOffset(2026, 1, 1, 0, 0, 0, TimeSpan.Zero));
var owner = Student();
var other = Student();
var settings = Configure();
Check(!settings.Enabled && settings.SessionTtl == TimeSpan.FromMinutes(30)
    && settings.Timeout == TimeSpan.FromSeconds(60) && settings.MaxSessions == 1000
    && settings.MaxSessionsPerUser == 5 && settings.MaxConcurrent == 4, "default settings");
Check(Configure(("DEEPSEEK_API_KEY", "fixture"), ("GEMINI_API_KEY", "fixture")).Provider == "deepseek",
    "automatic provider priority");
Check(Configure(("GEMINI_API_KEY", "fixture")).Enabled && Configure(("GEMINI_API_KEY", "fixture")).Provider == "gemini",
    "automatic Gemini when only its key is configured");
Check(!Configure(("DEEPSEEK_API_KEY", "fixture"), ("AI_ENABLED", "false")).Enabled, "explicit disable");
Expect<InvalidOperationException>(() => Configure(("AI_PROVIDER", "gemini"), ("DEEPSEEK_API_KEY", "fixture")));

var sessions = new AiConversations(settings with { MaxSessions = 3, MaxSessionsPerUser = 2 }, clock);
var first = sessions.Create(owner);
var second = sessions.Create(owner);
Expect<AiFailure>(() => sessions.Create(owner));
var third = sessions.Create(other);
Expect<AiFailure>(() => sessions.Create(Student()));
Expect<AiFailure>(() => sessions.Read(other with { Role = "ADMIN" }, first.Id));
sessions.Delete(owner, second.Id);
sessions.Delete(other, third.Id);

clock.Advance(TimeSpan.FromMinutes(29));
Check(sessions.Read(owner, first.Id).ExpiresAt == first.ExpiresAt, "reading preserves the idle deadline");
for (var turn = 0; turn < 11; turn++)
{
    await using var lease = sessions.Begin(owner, first.Id, $"Question {turn}");
    Check(sessions.Complete(lease, $"Answer {turn}", [], default), "turn commit");
}
var history = sessions.Read(owner, first.Id);
Check(history.Messages.Count == 20 && history.Messages[0].Content == "Question 1"
    && history.Messages[^1].Content == "Answer 10" && !history.Generating, "last ten complete turns");
Check(history.ExpiresAt == clock.GetUtcNow() + settings.SessionTtl, "generation refreshes the idle deadline");

await using (var pending = sessions.Begin(owner, first.Id, "Cancelled"))
{
    sessions.Cancel(owner, first.Id, Guid.NewGuid());
    Check(sessions.Read(owner, first.Id).Generating, "stale request id");
    using var abort = new CancellationTokenSource();
    abort.Cancel();
    Expect<OperationCanceledException>(() => sessions.Complete(pending, "Partial", [], abort.Token));
    sessions.Finish(pending);
}
Check(sessions.Read(owner, first.Id).Messages.SequenceEqual(history.Messages), "aborted turn is discarded");

await using (var pending = sessions.Begin(owner, first.Id, "Expire during generation"))
{
    clock.Advance(settings.SessionTtl);
    Check(!sessions.Complete(pending, "Late answer", [], default) && pending.Token.IsCancellationRequested, "expired generation");
    Expect<AiFailure>(() => sessions.Read(owner, first.Id));
}
var replacement = sessions.Create(owner);
await using (var pending = sessions.Begin(owner, replacement.Id, "Role changed"))
{
    Expect<AiFailure>(() => sessions.Read(owner with { Role = "ADMIN" }, replacement.Id));
    Check(pending.Token.IsCancellationRequested && !sessions.Complete(pending, "Late answer", [], default), "role-change invalidation");
    Expect<AiFailure>(() => sessions.Read(owner, replacement.Id));
}
Console.WriteLine("AI settings, ownership, quotas, history, cancellation and expiry checks passed.");

AiSettings Configure(params (string Key, string Value)[] values) => AiSettings.Load(new ConfigurationBuilder()
    .AddInMemoryCollection(values.Select(item => new KeyValuePair<string, string?>(item.Key, item.Value))).Build());

UserProfileResponse Student() => new(Guid.NewGuid(), "TEST", "Synthetic", null, null, null,
    "STUDENT", "ACTIVE", 0, null, clock.GetUtcNow(), "en-US");

static void Check(bool condition, string name)
{
    if (!condition) throw new InvalidOperationException($"Failed: {name}");
}

static void Expect<T>(Action operation) where T : Exception
{
    try { operation(); }
    catch (T) { return; }
    throw new InvalidOperationException($"Expected {typeof(T).Name}.");
}

sealed class ManualClock(DateTimeOffset now) : TimeProvider
{
    public override DateTimeOffset GetUtcNow() => now;
    internal void Advance(TimeSpan elapsed) => now += elapsed;
}
