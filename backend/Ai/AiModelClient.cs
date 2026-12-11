using System.Net.Http.Json;
using System.Text;
using System.Text.Json;

namespace LibSeat.Api;

internal sealed record AiToolDefinition(string Name, JsonElement schema, string Description);
internal sealed record AiToolCall(string? Id, string Name, string Arguments);
internal sealed record AiToolReply(AiToolCall Call, string Json);
internal sealed record AiUsage(int Input, int Output);
internal sealed record AiModelRound(IReadOnlyList<AiToolCall> Calls, object Assistant, AiUsage? Usage);

internal sealed partial class AiModelClient(HttpClient http, AiSettings settings)
{
    private bool Gemini => settings.Provider == "gemini";

    internal async Task<(AiReportSelection Selection, AiUsage Usage)> SelectReportAsync(AiReportDocument document, bool english, CancellationToken ct)
    {
        var payload = JsonSerializer.Serialize(new { document.Facts, document.AllowedSuggestions }, AiText.Wire);
        var history = CreateHistory([new("user", payload, [])], english);
        var body = new StringBuilder();
        var reply = await ReadRoundAsync(history, AiText.ReportPrompt(english), [], (part, _) =>
        {
            if (body.Length + part.Length > 12_000) throw new AiReportInvalidOutput();
            body.Append(part);
            return Task.CompletedTask;
        }, ct);
        if (reply.Calls.Count != 0) throw new AiReportInvalidOutput();
        try { return (AiReportContent.Validate(body.ToString(), document), reply.Usage ?? new(0, 0)); }
        catch (Exception error) when (error is JsonException or InvalidDataException) { throw new AiReportInvalidOutput(); }
    }

    internal List<object> CreateHistory(IReadOnlyList<AiTurn> prompt, bool english, bool analytics = false) =>
        prompt.Select(turn =>
        {
            var text = turn.Knowledge is null ? turn.Content : AiText.Message(english, "springAiGateway.message");
            if (turn.Results.Count != 0)
                text += AiText.Message(english, "springAiGateway.message2") + (analytics
                    ? AiAnalyticsTools.ForModel(turn.Results)!.ToJsonString() : JsonSerializer.Serialize(turn.Results, AiText.Wire));
            return Gemini ? GeminiContent(turn.Role == "assistant" ? "model" : "user", [new { text }]) : new { role = turn.Role, content = text };
        }).ToList();

    internal void AddToolExchange(List<object> history, AiModelRound round, IReadOnlyList<AiToolReply> replies)
    {
        history.Add(round.Assistant);
        if (Gemini)
        {
            var parts = replies.Select(reply => new
            {
                functionResponse = GeminiFunctionResponse(reply)
            }).Cast<object>().ToArray();
            history.Add(GeminiContent("user", parts));
        }
        else
        {
            foreach (var reply in replies)
                history.Add(new { role = "tool", tool_call_id = reply.Call.Id!, content = reply.Json });
        }
    }

    internal async Task<AiModelRound> ReadRoundAsync(List<object> history, string system, IReadOnlyList<AiToolDefinition> tools,
        Func<string, CancellationToken, Task> text, CancellationToken ct)
    {
        using var request = Gemini ? GeminiRequest(history, system, tools) : DeepSeekRequest(history, system, tools);
        using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct);
        response.EnsureSuccessStatusCode();
        if (response.Content.Headers.ContentType?.MediaType != "text/event-stream")
            throw new InvalidDataException("The provider did not return an event stream.");
        await using var stream = await response.Content.ReadAsStreamAsync(ct);
        using var reader = new StreamReader(stream, Encoding.UTF8);
        return Gemini ? await ParseGeminiAsync(reader, text, ct) : await ParseDeepSeekAsync(reader, text, ct);
    }

    private static async IAsyncEnumerable<string> EventsAsync(StreamReader reader,
        [System.Runtime.CompilerServices.EnumeratorCancellation] CancellationToken ct)
    {
        var frame = new StringBuilder();
        while (await reader.ReadLineAsync(ct) is { } line)
        {
            if (line.Length == 0)
            {
                if (frame.Length == 0) continue;
                yield return frame.ToString();
                frame.Clear();
            }
            else if (line.StartsWith("data:", StringComparison.Ordinal))
            {
                if (frame.Length != 0) frame.Append('\n');
                var start = line.Length > 5 && line[5] == ' ' ? 6 : 5;
                frame.Append(line.AsSpan(start));
                if (frame.Length > 1_000_000) throw new InvalidDataException("The provider event is too large.");
            }
        }
        // A frame without its terminating blank line is incomplete.
    }

    private static readonly JsonSerializerOptions OmitNull = new(AiText.Wire)
    {
        DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull
    };

    private static JsonContent Payload(object value, bool omitNull = false) =>
        JsonContent.Create(value, options: omitNull ? OmitNull : AiText.Wire);
}
