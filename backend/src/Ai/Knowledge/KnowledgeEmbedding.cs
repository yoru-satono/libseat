using System.Net.Http.Json;
using System.Text.Json;

namespace LibSeat.Api;

internal sealed class KnowledgeEmbedding(HttpClient http, KnowledgeSettings settings)
{
    internal const int Dimensions = 1024;
    private bool Gemini => settings.Provider == "gemini";

    internal async Task<string> FingerprintAsync(CancellationToken token)
    {
        if (Gemini)
            return $"gemini:{settings.Model}:1024:retrieval-query-document:l2-v1:{KnowledgeCatalog.Splitter}";

        using var response = await http.GetAsync(new Uri(settings.Endpoint, "api/tags"), token);
        using var json = await ReadAsync(response, token);
        foreach (var model in json.RootElement.GetProperty("models").EnumerateArray())
        {
            if (model.GetProperty("name").GetString() == settings.Model &&
                model.GetProperty("digest").GetString() is { Length: > 0 } digest)
                return $"{settings.Model}:{digest}:1024:{KnowledgeCatalog.Splitter}";
        }
        throw new InvalidOperationException("Pull the configured Ollama model before using the knowledge index.");
    }

    internal async Task<string> VectorAsync(string text, bool document, CancellationToken token)
    {
        using var request = Gemini ? GeminiRequest(text, document) : new HttpRequestMessage(HttpMethod.Post, new Uri(settings.Endpoint, "api/embed"))
        {
            Content = JsonContent.Create(new { model = settings.Model, input = new[] { text }, truncate = false, keep_alive = "10m" })
        };
        using var response = await http.SendAsync(request, token);
        using var json = await ReadAsync(response, token);
        var values = Gemini ? json.RootElement.GetProperty("embedding").GetProperty("values")
            : json.RootElement.GetProperty("embeddings").EnumerateArray().Single();
        if (values.GetArrayLength() != Dimensions) throw new InvalidDataException("Unexpected embedding dimensions.");
        var vector = values.EnumerateArray().Select(value => value.GetSingle()).ToArray();
        var squared = vector.Sum(value => (double)value * value);
        if (squared == 0 || !double.IsFinite(squared)) throw new InvalidDataException("Invalid embedding values.");
        if (Gemini)
        {
            var length = Math.Sqrt(squared);
            for (var i = 0; i < vector.Length; i++) vector[i] = (float)(vector[i] / length);
        }
        return JsonSerializer.Serialize(vector);
    }

    private HttpRequestMessage GeminiRequest(string text, bool document)
    {
        var prefix = settings.Endpoint.AbsolutePath.EndsWith("/v1beta/", StringComparison.Ordinal) ? "" : "v1beta/";
        var request = new HttpRequestMessage(HttpMethod.Post,
            new Uri(settings.Endpoint, $"{prefix}models/{Uri.EscapeDataString(settings.Model)}:embedContent"))
        {
            Content = JsonContent.Create(new
            {
                content = new { parts = new[] { new { text } } },
                taskType = document ? "RETRIEVAL_DOCUMENT" : "RETRIEVAL_QUERY",
                outputDimensionality = Dimensions
            })
        };
        request.Headers.Add("x-goog-api-key", settings.ApiKey);
        return request;
    }

    private static async Task<JsonDocument> ReadAsync(HttpResponseMessage response, CancellationToken token)
    {
        response.EnsureSuccessStatusCode();
        await using var stream = await response.Content.ReadAsStreamAsync(token);
        return await JsonDocument.ParseAsync(stream, cancellationToken: token);
    }
}
