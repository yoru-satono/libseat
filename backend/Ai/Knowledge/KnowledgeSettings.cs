using System.Globalization;
using Npgsql;

namespace LibSeat.Api;

internal sealed record KnowledgeSettings(string Connection, string Provider, string Model, Uri Endpoint,
    string? ApiKey, double Threshold, TimeSpan Timeout)
{
    internal static KnowledgeSettings? Load(IConfiguration config, bool writer = false)
    {
        if (!writer)
        {
            if (!ApiQuery.TryOptionalBoolean(config["AI_KNOWLEDGE_ENABLED"], out var enabled))
                throw new InvalidOperationException("AI_KNOWLEDGE_ENABLED must be a boolean.");
            if (enabled != true) return null;
        }

        var provider = Value("AI_EMBEDDING_PROVIDER")?.ToLowerInvariant() ?? "ollama";
        if (provider is not ("ollama" or "gemini"))
            throw new InvalidOperationException("AI_EMBEDDING_PROVIDER must be ollama or gemini.");
        var gemini = provider == "gemini";
        var key = Value("GEMINI_API_KEY");
        if (gemini && key is null) throw new InvalidOperationException("Gemini embeddings require GEMINI_API_KEY.");
        var model = Value("AI_EMBEDDING_MODEL") ?? (gemini ? "gemini-embedding-001" : "bge-m3:567m");
        if (gemini && model.StartsWith("models/", StringComparison.Ordinal)) model = model["models/".Length..];
        var endpoint = Url(gemini ? "GEMINI_BASE_URL" : "OLLAMA_BASE_URL",
            gemini ? "https://generativelanguage.googleapis.com" : "http://localhost:11434");
        var database = Url("AI_KNOWLEDGE_URL", "postgresql://localhost:55432/libseat_knowledge");
        if (database.Scheme != "postgresql" || database.AbsolutePath.Trim('/') is not { Length: > 0 } databaseName)
            throw new InvalidOperationException("AI_KNOWLEDGE_URL must identify a PostgreSQL database.");
        var user = writer ? Value("AI_KNOWLEDGE_INDEX_USER") ?? "knowledge_owner" : Value("AI_KNOWLEDGE_USER") ?? "knowledge_reader";
        var password = (writer ? null : Value("AI_KNOWLEDGE_READER_PASSWORD")) ?? Value("AI_KNOWLEDGE_DB_PASSWORD")
            ?? throw new InvalidOperationException(writer ? "Set AI_KNOWLEDGE_DB_PASSWORD." : "Set AI_KNOWLEDGE_READER_PASSWORD.");
        var connection = new NpgsqlConnectionStringBuilder
        {
            Host = database.Host, Port = database.Port == -1 ? 5432 : database.Port,
            Database = Uri.UnescapeDataString(databaseName), Username = user, Password = password
        };
        var thresholdText = Value("AI_KNOWLEDGE_THRESHOLD") ?? "0.45";
        if (!double.TryParse(thresholdText, CultureInfo.InvariantCulture, out var threshold) || !double.IsFinite(threshold) || threshold is < 0 or > 1)
            throw new InvalidOperationException("AI_KNOWLEDGE_THRESHOLD must be between 0 and 1.");
        var timeoutText = Value("AI_KNOWLEDGE_TIMEOUT") ?? "12s";
        if (!timeoutText.EndsWith('s') || !int.TryParse(timeoutText[..^1], NumberStyles.None, CultureInfo.InvariantCulture, out var seconds)
            || seconds < 1 || TimeSpan.FromSeconds(seconds).TotalMilliseconds > uint.MaxValue - 1)
            throw new InvalidOperationException("AI_KNOWLEDGE_TIMEOUT must be a positive timeout in seconds (e.g. 12s).");
        return new(connection.ConnectionString, provider, model, endpoint, key, threshold, TimeSpan.FromSeconds(seconds));

        string? Value(string name) => string.IsNullOrWhiteSpace(config[name]) ? null : config[name]!.Trim();

        Uri Url(string name, string fallback)
        {
            var value = Value(name) ?? fallback;
            if (name == "AI_KNOWLEDGE_URL" && value.StartsWith("jdbc:", StringComparison.Ordinal)) value = value[5..];
            if (!Uri.TryCreate(value.TrimEnd('/') + "/", UriKind.Absolute, out var url) ||
                (name == "AI_KNOWLEDGE_URL" ? url.Scheme != "postgresql" : url.Scheme is not ("http" or "https")) ||
                url.Host.Length == 0 || url.UserInfo.Length != 0 || url.Query.Length != 0 || url.Fragment.Length != 0)
                throw new InvalidOperationException($"{name} must be an absolute URL without credentials, query, or fragment.");
            return url;
        }
    }
}
