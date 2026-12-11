namespace LibSeat.Api;

internal enum AiPurpose { Personal, Analytics }

internal sealed record AiQueryResult(Guid Id, string Type, object Query, DateTimeOffset QueriedAt, object Data);
internal sealed record AiTurn(string Role, string Content, IReadOnlyList<AiQueryResult> Results, KnowledgeEvidence? Knowledge = null);

internal sealed record AiConversation(Guid Id, DateTimeOffset ExpiresAt, IReadOnlyList<AiTurn> Messages, bool Generating)
{
    public IReadOnlyList<AiActionView> Actions { get; init; } = [];
}

internal sealed class AiConversations(AiSettings settings, TimeProvider clock)
{
    private readonly object gate = new();
    private readonly Dictionary<Guid, Conversation> conversations = [];
    private readonly Dictionary<Guid, AiLease> active = [];
    private readonly HashSet<Guid> reports = [];

    private sealed class Conversation(UserProfileResponse user, DateTimeOffset now, AiPurpose purpose)
    {
        internal Guid Id { get; } = Guid.NewGuid();
        internal Guid Owner { get; } = user.Id;
        internal bool Administrator { get; } = user.Role == "ADMIN";
        internal AiPurpose Purpose { get; } = purpose;
        internal DateTimeOffset Touched { get; set; } = now;
        internal List<AiTurn> Messages { get; } = [];
        internal AiLease? Lease { get; set; }
        internal bool Closing { get; set; }
    }

    internal AiConversation Create(UserProfileResponse user, AiPurpose purpose = AiPurpose.Personal)
    {
        lock (gate)
        {
            Expire();
            if (conversations.Count >= settings.MaxSessions || conversations.Values.Count(value => value.Owner == user.Id) >= settings.MaxSessionsPerUser)
                throw new AiFailure("C0002", "aiConversations.message2");
            var conversation = new Conversation(user, clock.GetUtcNow(), purpose);
            conversations.Add(conversation.Id, conversation);
            return View(conversation);
        }
    }

    internal AiConversation Read(UserProfileResponse user, Guid id, AiPurpose purpose = AiPurpose.Personal)
    {
        lock (gate) return View(Owned(user, id, purpose));
    }

    internal void Delete(UserProfileResponse user, Guid id, AiPurpose purpose = AiPurpose.Personal)
    {
        lock (gate)
        {
            var conversation = Owned(user, id, purpose);
            Remove(conversation);
        }
    }

    internal void BeginClose(UserProfileResponse user, Guid id)
    {
        lock (gate)
        {
            var conversation = Owned(user, id);
            conversation.Closing = true;
            if (conversation.Lease is not { } lease) return;
            Release(conversation);
            lease.Stop();
        }
    }

    internal void EndClose(Guid id, bool committed)
    {
        lock (gate)
        {
            if (!conversations.TryGetValue(id, out var conversation)) return;
            if (committed) Remove(conversation);
            else conversation.Closing = false;
        }
    }

    internal void Cancel(UserProfileResponse user, Guid id, Guid requestId, AiPurpose purpose = AiPurpose.Personal)
    {
        lock (gate)
        {
            var conversation = Owned(user, id, purpose);
            if (conversation.Lease is { } lease && lease.RequestId == requestId)
            {
                Release(conversation);
                lease.Stop();
            }
        }
    }

    internal AiLease Begin(UserProfileResponse user, Guid id, string message, AiPurpose purpose = AiPurpose.Personal)
    {
        lock (gate)
        {
            var conversation = Owned(user, id, purpose);
            CheckAdmission(user.Id);

            var lease = new AiLease(id, user.Id, conversation.Administrator, purpose, [.. conversation.Messages, new("user", message, [])]);
            conversation.Lease = lease;
            conversation.Touched = clock.GetUtcNow();
            active.Add(user.Id, lease);
            return lease;
        }
    }

    internal IDisposable AcquireReport(Guid owner)
    {
        lock (gate)
        {
            CheckAdmission(owner);
            reports.Add(owner);
            return new ReportPermit(this, owner);
        }
    }

    private void CheckAdmission(Guid owner)
    {
        if (active.ContainsKey(owner) || reports.Contains(owner))
            throw new AiFailure("C0002", "aiRequestLimiter.message", "AI_OWNER_BUSY");
        if (active.Count + reports.Count >= settings.MaxConcurrent)
            throw new AiFailure("C0002", "aiRequestLimiter.message", "AI_CONCURRENCY_LIMIT");
    }

    private sealed class ReportPermit(AiConversations room, Guid owner) : IDisposable
    {
        private AiConversations? held = room;

        public void Dispose()
        {
            if (Interlocked.Exchange(ref held, null) is not { } current) return;
            lock (current.gate) current.reports.Remove(owner);
        }
    }

    internal bool Complete(AiLease lease, string text, IReadOnlyList<AiQueryResult> results, CancellationToken token, KnowledgeEvidence? knowledge = null)
    {
        lock (gate)
        {
            if (!TryMatch(lease, out var conversation)) return false;
            if (conversation.Touched + settings.SessionTtl <= clock.GetUtcNow())
            {
                Remove(conversation);
                return false;
            }
            token.ThrowIfCancellationRequested();
            conversation.Messages.Add(lease.Prompt[^1]);
            conversation.Messages.Add(new("assistant", text, results, knowledge));
            if (conversation.Messages.Count > 20) conversation.Messages.RemoveRange(0, conversation.Messages.Count - 20);
            Release(conversation);
            return true;
        }
    }

    internal void Finish(AiLease lease)
    {
        lock (gate)
            if (TryMatch(lease, out var conversation)) Release(conversation);
    }

    internal void Invalidate(AiLease lease)
    {
        lock (gate)
            if (TryMatch(lease, out var conversation)) Remove(conversation);
    }

    internal void InvalidateAnalytics(Guid owner)
    {
        lock (gate)
            foreach (var conversation in conversations.Values.Where(value => value.Owner == owner && value.Purpose == AiPurpose.Analytics).ToArray())
                Remove(conversation);
    }

    internal void RequireActive(AiLease lease, CancellationToken ct)
    {
        lock (gate)
        {
            ct.ThrowIfCancellationRequested();
            if (!TryMatch(lease, out var conversation) || conversation.Touched + settings.SessionTtl <= clock.GetUtcNow())
                throw new AiFailure("A0410", "error.A0410");
        }
    }

    private bool TryMatch(AiLease lease, out Conversation conversation) =>
        conversations.TryGetValue(lease.ConversationId, out conversation!) && ReferenceEquals(conversation.Lease, lease);

    private Conversation Owned(UserProfileResponse user, Guid id, AiPurpose purpose = AiPurpose.Personal)
    {
        Expire();
        if (!conversations.TryGetValue(id, out var conversation) || conversation.Owner != user.Id ||
            conversation.Purpose != purpose || conversation.Closing)
            throw new AiFailure("A0410", "error.A0410");
        if (conversation.Administrator == (user.Role == "ADMIN")) return conversation;
        Remove(conversation);
        throw new AiFailure("A0410", "aiConversations.message");
    }

    private void Expire()
    {
        var now = clock.GetUtcNow();
        foreach (var conversation in conversations.Values.Where(value => !value.Closing && value.Touched + settings.SessionTtl <= now).ToArray())
            Remove(conversation);
    }

    private void Remove(Conversation conversation)
    {
        conversations.Remove(conversation.Id);
        if (conversation.Lease is not { } lease) return;
        Release(conversation);
        lease.Stop();
    }

    private void Release(Conversation conversation)
    {
        active.Remove(conversation.Owner);
        conversation.Lease = null;
        conversation.Touched = clock.GetUtcNow();
    }

    private AiConversation View(Conversation value) =>
        new(value.Id, value.Touched + settings.SessionTtl, value.Messages.ToArray(), value.Lease is not null);
}

internal sealed class AiLease(Guid conversationId, Guid owner, bool administrator, AiPurpose purpose, IReadOnlyList<AiTurn> prompt) : IAsyncDisposable
{
    private readonly CancellationTokenSource stop = new();
    private Task stopped = Task.CompletedTask;

    internal Guid ConversationId { get; } = conversationId;
    internal Guid RequestId { get; } = Guid.NewGuid();
    internal Guid Owner { get; } = owner;
    internal bool Administrator { get; } = administrator;
    internal AiPurpose Purpose { get; } = purpose;
    internal IReadOnlyList<AiTurn> Prompt { get; } = prompt;
    internal CancellationToken Token => stop.Token;

    internal void Stop() => stopped = stop.CancelAsync();

    public async ValueTask DisposeAsync()
    {
        await stopped;
        stop.Dispose();
    }
}
