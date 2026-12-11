using System.Text.Json;

namespace LibSeat.Api;

internal sealed class AiActionTools(AiActionService actions, AiConversations conversations, AiLease lease, bool english)
{
    private sealed record PrepareQuery(Guid? SourceResultId, Guid? TargetId);
    private AiActionSelection? selection;
    private AiActionView? prepared;

    internal static bool Handles(string name) => name is "prepareReservation" or "prepareCancellation";

    internal static IEnumerable<AiToolDefinition> Describe(bool english)
    {
        string[] required = ["sourceResultId", "targetId"];
        yield return AiQueryTools.Describe<PrepareQuery>("prepareReservation", english, required);
        yield return AiQueryTools.Describe<PrepareQuery>("prepareCancellation", english, required);
    }

    internal async Task<(AiToolReply Reply, AiActionView? Proposal)> PrepareAsync(AiToolCall call,
        IReadOnlyList<AiQueryResult> current, CancellationToken ct)
    {
        try
        {
            var query = JsonSerializer.Deserialize<PrepareQuery>(call.Arguments, AiQueryTools.Input);
            if (query?.SourceResultId is not { } reference || query.TargetId is not { } target)
                throw new JsonException();
            var source = current.Concat(lease.Prompt.SelectMany(turn => turn.Results)).FirstOrDefault(result => result.Id == reference)
                ?? throw new AiFailure("A0400", "aiToolExecution.message");
            var next = AiActionSelection.Resolve(call.Name == "prepareReservation" ? "CREATE" : "CANCEL", source, target);
            if (selection is not null && selection != next) throw new AiFailure("A0400", "aiToolExecution.message2");
            prepared = prepared is null
                ? await actions.PrepareAsync(lease.Owner, lease.Administrator, lease.ConversationId, lease.RequestId,
                    source.Id, next, () => conversations.RequireActive(lease, ct), english, ct)
                : await actions.GetAsync(lease.Owner, prepared.Id, false, english, ct);
            selection = next;
            return (new(call, JsonSerializer.Serialize(prepared, AiText.Wire)), prepared);
        }
        catch (JsonException) { return Reject("A0400", AiText.Message(english, "aiToolExecution.message3")); }
        catch (AiActionRejected error) { return Reject(error.Error.Code, error.Error.Message); }
        catch (AiFailure failure) { return Reject(failure.Code, failure.Result<object>(english).Message); }

        (AiToolReply, AiActionView?) Reject(string code, string message) =>
            (new(call, JsonSerializer.Serialize(new { code, message }, AiText.Wire)), null);
    }
}
