using System.Globalization;
using System.Text.Json;

namespace LibSeat.Api;

internal static class AiText
{
    internal static readonly TimeZoneInfo Zone = TimeZoneInfo.FindSystemTimeZoneById("Asia/Shanghai");
    internal static readonly JsonSerializerOptions Wire = new(JsonSerializerDefaults.Web);
    private static readonly Language Chinese = new("zh-CN");
    private static readonly Language English = new("en-US");

    internal static string Message(bool english, string key) => (english ? English : Chinese).Messages[key];
    internal static string? FindMessage(bool english, string key) => (english ? English : Chinese).Messages.GetValueOrDefault(key);
    internal static string ReportPrompt(bool english) => (english ? English : Chinese).Report;
    internal static string Description(bool english, string name) => (english ? English : Chinese).Tools[name];
    internal static string KnowledgePrompt(bool english, KnowledgeEvidence evidence, bool analytics = false) =>
        "\n\n" + (english ? English : Chinese).Knowledge + "\n" +
        (analytics ? Message(english, "knowledgeAdvisor.message") : "") + "<knowledge_evidence>" +
        JsonSerializer.Serialize(evidence, Wire) + "</knowledge_evidence>";

    internal static string SystemPrompt(bool english, DateTimeOffset now, bool analytics = false)
    {
        var language = english ? English : Chinese;
        return Message(english, "springAiGateway.message3")
            .Replace("{instructions}", analytics ? language.Analytics : language.Prompt, StringComparison.Ordinal)
            .Replace("{now}", TimeZoneInfo.ConvertTime(now, Zone).ToString("O", CultureInfo.InvariantCulture), StringComparison.Ordinal);
    }

    private sealed class Language(string locale)
    {
        internal string Prompt { get; } = Read(locale);
        internal string Analytics { get; } = Read("analytics-" + locale);
        internal string Knowledge { get; } = Read("knowledge-" + locale);
        internal string Report { get; } = Read("report-" + locale);
        internal Dictionary<string, string> Tools { get; } = Properties("tools-" + locale);
        internal Dictionary<string, string> Messages { get; } = Properties("messages-" + locale);
    }

    private static string Read(string name)
    {
        using var stream = typeof(AiText).Assembly.GetManifestResourceStream($"LibSeat.Ai.{name}.txt")!;
        using var reader = new StreamReader(stream);
        return reader.ReadToEnd().TrimEnd();
    }

    private static Dictionary<string, string> Properties(string name) => Read(name)
        .Split('\n', StringSplitOptions.RemoveEmptyEntries)
        .Select(line => line.TrimEnd('\r').Split('=', 2))
        .ToDictionary(parts => parts[0], parts => parts[1].TrimStart(' ', '\t')
            .Replace("\\n", "\n", StringComparison.Ordinal).Replace("\\ ", " ", StringComparison.Ordinal)
            .Replace("\\u0020", " ", StringComparison.Ordinal), StringComparer.Ordinal);
}

internal sealed class AiFailure(string code, string messageKey, string? reason = null) : Exception(messageKey)
{
    internal string Code { get; } = code;
    internal string? Reason { get; } = reason;

    internal ApiResult<T> Result<T>(bool english) where T : class =>
        ApiResult<T>.Failure(Code, AiText.Message(english, Message)) with { Reason = Reason };
}
