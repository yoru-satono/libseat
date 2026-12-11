using System.Diagnostics;
using System.Diagnostics.Metrics;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Http.Features;

namespace LibSeat.Api;

internal sealed class AiChatService(AiSettings settings, AiConversations conversations, AiModelClient model,
    AiQueryTools tools, AiActionService actionService, KnowledgeService knowledge, AuthAccounts accounts, TimeProvider clock, ILogger<AiChatService> logger)
{
    private static readonly Meter Meter = new("LibSeat.Ai");
    private static readonly Counter<long> Requests = Meter.CreateCounter<long>("libseat.ai.requests");
    private static readonly Histogram<double> Duration = Meter.CreateHistogram<double>("libseat.ai.duration", "ms");
    private static readonly Counter<long> ModelCalls = Meter.CreateCounter<long>("libseat.ai.model.calls");
    private static readonly Counter<long> Tokens = Meter.CreateCounter<long>("libseat.ai.tokens");
    private static readonly Counter<long> UsageMissing = Meter.CreateCounter<long>("libseat.ai.usage.missing");

    internal async Task StreamAsync(HttpContext context, AiLease lease, bool english)
    {
        await using var held = lease;
        using var timeout = new CancellationTokenSource(settings.Timeout, clock);
        using var expiry = new CancellationTokenSource(settings.SessionTtl, clock);
        using var linked = CancellationTokenSource.CreateLinkedTokenSource(context.RequestAborted, lease.Token, timeout.Token, expiry.Token);
        var token = linked.Token;
        var started = Stopwatch.GetTimestamp();
        var outcome = "cancelled";
        var inputTokens = 0;
        var outputTokens = 0;

        var response = context.Response;
        response.ContentType = "text/event-stream";
        response.Headers.CacheControl = "no-store";
        response.Headers["X-Accel-Buffering"] = "no";
        context.Features.Get<IHttpResponseBodyFeature>()?.DisableBuffering();

        try
        {
            await EventAsync(response, "start", new { lease.RequestId, lease.ConversationId }, token);
            var evidence = await knowledge.SearchAsync(lease, english, token);
            if (evidence.Sources.Count != 0) await VerifyAccountAsync(lease, token);
            await EventAsync(response, "knowledge_sources", evidence, token);
            var history = model.CreateHistory(lease.Prompt, english);
            var instructions = AiText.SystemPrompt(english, clock.GetUtcNow()) + AiText.KnowledgePrompt(english, evidence);
            var actionTools = new AiActionTools(actionService, conversations, lease, english);
            AiToolDefinition[] definitions = [.. AiQueryTools.Describe(english), .. AiActionTools.Describe(english)];
            var results = new List<AiQueryResult>();
            var answer = new StringBuilder();
            var executions = 0;
            for (var round = 0; round < 6; round++)
            {
                ModelCalls.Add(1);
                var completion = await model.ReadRoundAsync(history, instructions, definitions, AppendTextAsync, token);
                if (completion.Usage is { } usage)
                {
                    inputTokens = checked(inputTokens + usage.Input);
                    outputTokens = checked(outputTokens + usage.Output);
                }

                if (completion.Calls.Count == 0)
                {
                    if (answer.Length == 0)
                    {
                        outcome = "failed";
                        await ErrorAsync("AI_EMPTY_RESPONSE", "aiService.message4");
                        return;
                    }

                    await VerifyAccountAsync(lease, token);
                    if (!conversations.Complete(lease, answer.ToString(), results.ToArray(), token, evidence)) return;
                    outcome = "succeeded";
                    await EventAsync(response, "done", new { inputTokens, outputTokens, usageKnown = inputTokens > 0 || outputTokens > 0 },
                        context.RequestAborted);
                    return;
                }

                var replies = new List<AiToolReply>();
                foreach (var call in completion.Calls)
                {
                    if (++executions > 8) throw new InvalidDataException("AI tool budget exhausted.");
                    await VerifyAccountAsync(lease, token);
                    using var queryTimeout = CancellationTokenSource.CreateLinkedTokenSource(token);
                    queryTimeout.CancelAfter(TimeSpan.FromSeconds(5));
                    if (AiActionTools.Handles(call.Name))
                    {
                        var (proposalReply, proposal) = await actionTools.PrepareAsync(call, results, queryTimeout.Token);
                        replies.Add(proposalReply);
                        if (proposal is not null) await EventAsync(response, "action_proposed", proposal, token);
                        continue;
                    }
                    var (reply, result) = await tools.ExecuteAsync(call, lease.Owner, english, queryTimeout.Token);
                    replies.Add(reply);
                    if (result is null) continue;
                    results.Add(result);
                    await EventAsync(response, "tool_result", result, token);
                }
                model.AddToolExchange(history, completion, replies);
            }
            throw new InvalidDataException("AI model round budget exhausted.");

            async Task AppendTextAsync(string text, CancellationToken ct)
            {
                if (answer.Length + text.Length > 20_000) throw new InvalidDataException("AI answer too long.");
                answer.Append(text);
                await EventAsync(response, "delta", new { text }, ct);
            }
        }
        catch (Exception) when (context.RequestAborted.IsCancellationRequested || lease.Token.IsCancellationRequested || expiry.IsCancellationRequested)
        {
            if (expiry.IsCancellationRequested) conversations.Invalidate(lease);
        }
        catch (Exception) when (timeout.IsCancellationRequested)
        {
            outcome = "timeout";
            await ErrorAsync("AI_RESPONSE_TIMEOUT", "aiService.message2");
        }
        catch (IOException) when (outcome == "succeeded")
        {
            // The answer already committed. The client may reload the completed history.
        }
        catch (Exception error)
        {
            outcome = "failed";
            logger.LogWarning("AI request {RequestId} failed ({ErrorType})", lease.RequestId, error.GetType().Name);
            await ErrorAsync("AI_GENERATION_FAILED", "aiService.message3");
        }
        finally
        {
            conversations.Finish(lease);
            Requests.Add(1, new KeyValuePair<string, object?>("outcome", outcome));
            var elapsed = Stopwatch.GetElapsedTime(started).TotalMilliseconds;
            Duration.Record(elapsed, new KeyValuePair<string, object?>("outcome", outcome));
            var usageKnown = inputTokens > 0 || outputTokens > 0;
            if (usageKnown)
            {
                Tokens.Add(inputTokens, new KeyValuePair<string, object?>("kind", "input"));
                Tokens.Add(outputTokens, new KeyValuePair<string, object?>("kind", "output"));
            }
            else UsageMissing.Add(1);
            logger.LogInformation("AI request {RequestId} {Outcome} in {DurationMs} ms, input {InputTokens}, output {OutputTokens}, usage known {UsageKnown}",
                lease.RequestId, outcome, elapsed, inputTokens, outputTokens, usageKnown);
        }

        async Task ErrorAsync(string reason, string key)
        {
            if (context.RequestAborted.IsCancellationRequested || lease.Token.IsCancellationRequested) return;
            try
            {
                await EventAsync(response, "error", new { code = "C0002", message = AiText.Message(english, key), reason },
                    context.RequestAborted);
            }
            catch (Exception error) when (error is IOException or OperationCanceledException) { }
        }
    }

    private async Task VerifyAccountAsync(AiLease lease, CancellationToken token)
    {
        var current = await accounts.FindAsync(lease.Owner, token);
        if (current is null || current.LoginError(clock.GetUtcNow()) is not null || (current.Profile.Role == "ADMIN") != lease.Administrator)
        {
            try
            {
                if (current is not null && (current.Profile.Role == "ADMIN") != lease.Administrator)
                    await actionService.CloseAsync(lease.Owner, lease.ConversationId, english: false, token);
            }
            finally { conversations.Invalidate(lease); }
            throw new OperationCanceledException(token);
        }
    }

    private static async Task EventAsync(HttpResponse response, string name, object payload, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        await response.WriteAsync($"event: {name}\ndata: {JsonSerializer.Serialize(payload, AiText.Wire)}\n\n", ct);
        await response.Body.FlushAsync(ct);
    }
}
