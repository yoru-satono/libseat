using System.Text.Json;

namespace LibSeat.Api;

internal sealed partial class AiModelClient
{
    private HttpRequestMessage GeminiRequest(List<object> history, string system, IReadOnlyList<AiToolDefinition> tools)
    {
        var generation = new Dictionary<string, object> { ["maxOutputTokens"] = settings.MaxOutputTokens };
        if (settings.GeminiThinkingLevel != "DEFAULT")
            generation["thinkingConfig"] = new { thinkingLevel = settings.GeminiThinkingLevel };
        var model = settings.Model.StartsWith("models/", StringComparison.Ordinal) ? settings.Model["models/".Length..] : settings.Model;
        var relative = (settings.BaseUrl.AbsolutePath.EndsWith("/v1beta/", StringComparison.Ordinal) ? "" : "v1beta/") +
            $"models/{Uri.EscapeDataString(model)}:streamGenerateContent?alt=sse";
        var request = new HttpRequestMessage(HttpMethod.Post, new Uri(settings.BaseUrl, relative))
        {
            Content = Payload(new
            {
                contents = history,
                systemInstruction = new { parts = new[] { new { text = system } } },
                generationConfig = generation,
                tools = tools.Count == 0 ? null : new[] { new { functionDeclarations = tools.Select(tool => new
                {
                    name = tool.Name,
                    description = tool.Description,
                    parametersJsonSchema = tool.schema
                }) } }
            }, omitNull: true)
        };
        request.Headers.Add("x-goog-api-key", settings.Key);
        return request;
    }

    private static object GeminiContent(string role, IReadOnlyList<object> parts) => new { role, parts };

    private static Dictionary<string, object> GeminiFunctionResponse(AiToolReply reply)
    {
        var response = new Dictionary<string, object>
        {
            ["name"] = reply.Call.Name,
            ["response"] = JsonSerializer.Deserialize<JsonElement>(reply.Json)
        };
        if (reply.Call.Id is not null) response["id"] = reply.Call.Id;
        return response;
    }

    private static async Task<AiModelRound> ParseGeminiAsync(StreamReader reader, Func<string, CancellationToken, Task> text,
        CancellationToken ct)
    {
        var parts = new List<object>();
        var calls = new List<AiToolCall>();
        AiUsage? usage = null;
        string? finish = null;
        await foreach (var frame in EventsAsync(reader, ct))
        {
            using var document = JsonDocument.Parse(frame);
            var root = document.RootElement;
            if (root.TryGetProperty("error", out _)) throw new InvalidDataException("Gemini returned an error.");
            if (root.TryGetProperty("usageMetadata", out var tokens))
            {
                var input = tokens.TryGetProperty("promptTokenCount", out var prompt) ? prompt.GetInt32() : 0;
                var output = tokens.TryGetProperty("candidatesTokenCount", out var count) ? count.GetInt32() : 0;
                if (tokens.TryGetProperty("thoughtsTokenCount", out var thoughts)) output = checked(output + thoughts.GetInt32());
                usage = new(input, output);
            }
            if (!root.TryGetProperty("candidates", out var candidates) || candidates.GetArrayLength() == 0) continue;
            var candidate = candidates[0];
            if (candidate.TryGetProperty("finishReason", out var reason)) finish = reason.GetString();
            if (!candidate.TryGetProperty("content", out var content) || !content.TryGetProperty("parts", out var chunks)) continue;
            foreach (var part in chunks.EnumerateArray())
            {
                var thought = part.TryGetProperty("thought", out var flag) && flag.ValueKind == JsonValueKind.True;
                if (part.TryGetProperty("functionCall", out var call))
                {
                    var name = call.GetProperty("name").GetString();
                    if (string.IsNullOrWhiteSpace(name) || calls.Count == 8) throw new InvalidDataException("Invalid Gemini tool call.");
                    calls.Add(new(call.TryGetProperty("id", out var id) ? id.GetString() : null, name,
                        call.TryGetProperty("args", out var args) ? args.GetRawText() : "{}"));
                }
                if (!thought && part.TryGetProperty("text", out var word) && word.GetString() is { Length: > 0 } value)
                    await text(value, ct);

                // Retain native parts and signatures for the provider's next request in this answer.
                parts.Add(part.Clone());
            }
        }
        if (finish is not ("STOP" or "MAX_TOKENS"))
            throw new InvalidDataException("Gemini generation did not complete.");
        return new(calls, GeminiContent("model", parts), usage);
    }
}
