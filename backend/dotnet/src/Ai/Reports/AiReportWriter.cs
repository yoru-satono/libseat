using System.Text;
using System.Text.Json;

namespace LibSeat.Api;

internal sealed class AiReportInvalidOutput : Exception;

internal static class AiReportWriter
{
    internal static async Task<(AiReportSelection Selection, AiUsage Usage)> SelectAsync(AiModelClient model,
        AiReportDocument document, bool english, CancellationToken ct)
    {
        var payload = JsonSerializer.Serialize(new { document.Facts, document.AllowedSuggestions }, AiText.Wire);
        var history = model.CreateHistory([("user", payload)]);
        var body = new StringBuilder();
        var reply = await model.ReadRoundAsync(history, AiText.ReportPrompt(english), [], (part, _) =>
        {
            if (body.Length + part.Length > 12_000) throw new AiReportInvalidOutput();
            body.Append(part);
            return Task.CompletedTask;
        }, ct);
        if (reply.Calls.Count != 0) throw new AiReportInvalidOutput();
        try { return (AiReportContent.Validate(body.ToString(), document), reply.Usage ?? new(0, 0)); }
        catch (Exception error) when (error is JsonException or InvalidDataException) { throw new AiReportInvalidOutput(); }
    }
}
