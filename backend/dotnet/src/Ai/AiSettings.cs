using System.Globalization;

namespace LibSeat.Api;

internal sealed record AiSettings(bool Enabled, string Provider, string Key, Uri BaseUrl, string Model,
    string GeminiThinkingLevel, int MaxOutputTokens, TimeSpan Timeout, TimeSpan SessionTtl,
    int MaxSessions, int MaxSessionsPerUser, int MaxConcurrent)
{
    internal static AiSettings Load(IConfiguration config)
    {
        var deepseekKey = Value("Ai:DeepSeek:ApiKey", "DEEPSEEK_API_KEY");
        var geminiKey = Value("Ai:Gemini:ApiKey", "GEMINI_API_KEY");
        var provider = Value("Ai:Provider", "AI_PROVIDER")?.ToLowerInvariant();
        if (provider is not (null or "deepseek" or "gemini"))
            throw new InvalidOperationException("AI_PROVIDER must be deepseek or gemini.");
        var selected = provider ?? (deepseekKey is not null || geminiKey is null ? "deepseek" : "gemini");
        var gemini = selected == "gemini";
        var key = gemini ? geminiKey : deepseekKey;
        var switchValue = Value("Ai:Enabled", "AI_ENABLED");
        if (!ApiQuery.TryOptionalBoolean(switchValue, out var configured))
            throw new InvalidOperationException("AI_ENABLED must be a boolean.");
        var enabled = configured ?? key is not null;
        if (configured != false && key is null && (enabled || provider is not null))
            throw new InvalidOperationException($"The selected AI provider requires {(gemini ? "GEMINI" : "DEEPSEEK")}_API_KEY.");

        var prefix = gemini ? "GEMINI" : "DEEPSEEK";
        var section = gemini ? "Ai:Gemini" : "Ai:DeepSeek";
        var defaultBase = gemini ? "https://generativelanguage.googleapis.com" : "https://api.deepseek.com";
        var address = enabled ? Value(section + ":BaseUrl", prefix + "_BASE_URL") ?? defaultBase : defaultBase;
        if (!Uri.TryCreate(address.TrimEnd('/') + "/", UriKind.Absolute, out var url) ||
            url.Scheme is not ("https" or "http") || url.UserInfo.Length != 0 || url.Query.Length != 0 || url.Fragment.Length != 0)
            throw new InvalidOperationException("AI provider base URL must be an absolute HTTP(S) URL without credentials, query or fragment.");
        var model = Value(section + ":Model", prefix + "_MODEL") ?? (gemini ? "gemini-3.5-flash-lite" : "deepseek-flash");
        var thinking = Value("Ai:Gemini:ThinkingLevel", "GEMINI_THINKING_LEVEL")?.ToUpperInvariant() ?? "MINIMAL";
        if (enabled && gemini && thinking is not ("DEFAULT" or "MINIMAL" or "LOW" or "MEDIUM" or "HIGH"))
            throw new InvalidOperationException("GEMINI_THINKING_LEVEL must be DEFAULT, MINIMAL, LOW, MEDIUM or HIGH.");

        return new(enabled, selected, key ?? "", url, model, thinking, Limit("MaxOutputTokens", "AI_MAX_OUTPUT_TOKENS", 1024),
            Duration("Timeout", "AI_TIMEOUT", TimeSpan.FromSeconds(60)), Duration("SessionTtl", "AI_SESSION_TTL", TimeSpan.FromMinutes(30)),
            Limit("MaxSessions", "AI_MAX_SESSIONS", 1000), Limit("MaxSessionsPerUser", "AI_MAX_SESSIONS_PER_USER", 5),
            Limit("MaxConcurrent", "AI_MAX_CONCURRENT", 4));

        string? Value(string keyName, string environmentName) =>
            NonBlank(config[keyName]) ?? NonBlank(config[environmentName]);

        int Limit(string name, string environmentName, int fallback)
        {
            var raw = Value("Ai:" + name, environmentName);
            if (raw is null) return fallback;
            if (int.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var result) && result > 0) return result;
            throw new InvalidOperationException($"Ai:{name} must be a positive integer.");
        }

        TimeSpan Duration(string name, string environmentName, TimeSpan fallback)
        {
            var raw = Value("Ai:" + name, environmentName);
            if (raw is null) return fallback;
            var span = TimeSpan.Zero;
            if (raw.Length > 1 && int.TryParse(raw[..^1], NumberStyles.None, CultureInfo.InvariantCulture, out var count) && count > 0)
            {
                if (raw[^1] == 's') span = TimeSpan.FromSeconds(count);
                if (raw[^1] == 'm') span = TimeSpan.FromMinutes(count);
            }
            else if (raw.Contains(':')) TimeSpan.TryParse(raw, CultureInfo.InvariantCulture, out span);
            if (span > TimeSpan.Zero && span.TotalMilliseconds <= uint.MaxValue - 1) return span;
            throw new InvalidOperationException($"Ai:{name} must be a positive duration supported by a .NET timer.");
        }
    }

    private static string? NonBlank(string? text) => string.IsNullOrWhiteSpace(text) ? null : text.Trim();
}
