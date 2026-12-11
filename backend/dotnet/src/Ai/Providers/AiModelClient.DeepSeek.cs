using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;

namespace LibSeat.Api;

internal sealed partial class AiModelClient
{
    private HttpRequestMessage DeepSeekRequest(List<object> history, string system, IReadOnlyList<AiToolDefinition> tools)
    {
        object[] messages = [new { role = "system", content = system }, .. history];
        var request = new HttpRequestMessage(HttpMethod.Post, new Uri(settings.BaseUrl, "chat/completions"))
        {
            Content = Payload(new
            {
                model = settings.Model,
                messages,
                stream = true,
                stream_options = new { include_usage = true },
                max_tokens = settings.MaxOutputTokens,
                thinking = new { type = "disabled" },
                tools = tools.Count == 0 ? null : tools.Select(tool => new
                {
                    type = "function",
                    function = new { name = tool.Name, description = tool.Description, parameters = tool.schema }
                })
            }, omitNull: true)
        };
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", settings.Key);
        return request;
    }

    private sealed class ToolParts
    {
        internal string? Id;
        internal string? Name;
        internal StringBuilder Arguments { get; } = new();
    }

    private static async Task<AiModelRound> ParseDeepSeekAsync(StreamReader reader, Func<string, CancellationToken, Task> text,
        CancellationToken ct)
    {
        var calls = new SortedDictionary<int, ToolParts>();
        var content = new StringBuilder();
        var reasoning = new StringBuilder();
        AiUsage? usage = null;
        string? finish = null;
        var done = false;
        await foreach (var frame in EventsAsync(reader, ct))
        {
            if (frame == "[DONE]")
            {
                done = true;
                break;
            }
            using var document = JsonDocument.Parse(frame);
            var root = document.RootElement;
            if (root.TryGetProperty("error", out _)) throw new InvalidDataException("DeepSeek returned an error.");
            if (root.TryGetProperty("usage", out var tokens) && tokens.ValueKind == JsonValueKind.Object)
                usage = new(tokens.GetProperty("prompt_tokens").GetInt32(), tokens.GetProperty("completion_tokens").GetInt32());
            if (!root.TryGetProperty("choices", out var choices) || choices.GetArrayLength() == 0) continue;
            var choice = choices[0];
            if (choice.TryGetProperty("finish_reason", out var reason) && reason.ValueKind == JsonValueKind.String)
                finish = reason.GetString();
            if (!choice.TryGetProperty("delta", out var delta)) continue;
            if (delta.TryGetProperty("reasoning_content", out var thinking)) reasoning.Append(thinking.GetString());
            if (delta.TryGetProperty("content", out var word) && word.GetString() is { Length: > 0 } part)
            {
                await text(part, ct);
                content.Append(part);
            }
            if (!delta.TryGetProperty("tool_calls", out var fragments)) continue;
            foreach (var fragment in fragments.EnumerateArray())
            {
                var index = fragment.GetProperty("index").GetInt32();
                if (index is < 0 or >= 8) throw new InvalidDataException("Invalid DeepSeek tool index.");
                if (!calls.TryGetValue(index, out var call)) calls.Add(index, call = new());
                if (fragment.TryGetProperty("id", out var id)) call.Id ??= id.GetString();
                if (!fragment.TryGetProperty("function", out var function)) continue;
                if (function.TryGetProperty("name", out var name)) call.Name ??= name.GetString();
                if (function.TryGetProperty("arguments", out var args)) call.Arguments.Append(args.GetString());
                if (call.Arguments.Length > 20_000) throw new InvalidDataException("The tool input is too large.");
            }
        }

        if (!done || finish is not ("stop" or "length" or "tool_calls") || (calls.Count != 0) != (finish == "tool_calls"))
            throw new InvalidDataException("DeepSeek generation did not complete.");
        var requested = calls.Values.Select(call =>
        {
            if (string.IsNullOrWhiteSpace(call.Id) || string.IsNullOrWhiteSpace(call.Name))
                throw new InvalidDataException("DeepSeek returned a tool call without an ID or name.");
            return new AiToolCall(call.Id, call.Name, call.Arguments.ToString());
        }).ToArray();
        if (requested.Select(call => call.Id).Distinct().Count() != requested.Length)
            throw new InvalidDataException("DeepSeek repeated a tool call ID.");

        var assistant = new Dictionary<string, object?>
        {
            ["role"] = "assistant",
            ["content"] = content.ToString(),
            ["tool_calls"] = requested.Select(call => new
            {
                id = call.Id, type = "function", function = new { name = call.Name, arguments = call.Arguments }
            }).ToArray()
        };
        if (reasoning.Length != 0) assistant["reasoning_content"] = reasoning.ToString();
        return new(requested, assistant, usage);
    }
}
