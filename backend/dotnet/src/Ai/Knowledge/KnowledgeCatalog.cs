using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace LibSeat.Api;

internal sealed record KnowledgeSource(string Id, string Title, string Audience, string Scope, string File);
internal sealed record KnowledgeChapter(string SourceId, string Title, string SectionId, string Heading,
    string Audience, string Scope, string Version, string Body);
internal sealed record KnowledgeChunk(KnowledgeChapter Chapter, string Text, string Hash);

internal sealed record KnowledgeCatalog(IReadOnlyList<KnowledgeChapter> Chapters, IReadOnlyList<KnowledgeChunk> Chunks, string Hash)
{
    internal const string Splitter = "paragraph-600-overlap-100-v1";
    private static readonly Regex SourceId = new(@"^[a-z0-9-]+\z");
    private static readonly Regex FileName = new(@"^[a-z0-9-]+\.md\z");
    private static readonly Regex Heading = new(@"^## ([a-z0-9-]+) \| (.+)$", RegexOptions.Multiline);
    private static readonly JsonSerializerOptions ManifestJson = new(JsonSerializerDefaults.Web)
    {
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
    };

    internal static KnowledgeCatalog Load()
    {
        var sources = new[] { "catalog.json", "catalog-en-US.json" }
            .SelectMany(file => JsonSerializer.Deserialize<KnowledgeSource[]>(Read(file), ManifestJson)!);
        return Create(sources, Read);
    }

    internal static KnowledgeCatalog Create(IEnumerable<KnowledgeSource> sources, Func<string, string> read)
    {
        var chapters = new List<KnowledgeChapter>();
        var ids = new HashSet<string>();
        var hashes = new StringBuilder(Splitter);
        foreach (var source in sources)
        {
            if (!SourceId.IsMatch(source.Id) || !ids.Add(source.Id) || source.Audience is not ("USER" or "ADMIN") ||
                source.Scope != "GLOBAL" || !FileName.IsMatch(source.File))
                throw new InvalidDataException("Invalid knowledge manifest.");

            var body = read(source.File).Replace("\r\n", "\n", StringComparison.Ordinal);
            var version = Sha256(JsonSerializer.Serialize(source, ManifestJson) + body);
            hashes.Append(source.Id).Append(version);
            chapters.AddRange(Parse(source, body, version));
        }
        return new(chapters, chapters.SelectMany(Split).ToArray(), Sha256(hashes.ToString()));
    }

    private static IEnumerable<KnowledgeChapter> Parse(KnowledgeSource source, string text, string version)
    {
        var matches = Heading.Matches(text);
        if (matches.Count == 0) throw new InvalidDataException("Knowledge source has no sections.");
        var ids = new HashSet<string>();
        for (var i = 0; i < matches.Count; i++)
        {
            var heading = matches[i];
            var id = heading.Groups[1].Value;
            var end = i + 1 == matches.Count ? text.Length : matches[i + 1].Index;
            var body = text[(heading.Index + heading.Length)..end].Trim();
            if (!ids.Add(id) || body.Length == 0) throw new InvalidDataException("Duplicate or empty knowledge section.");
            yield return new(source.Id, source.Title, id, heading.Groups[2].Value.Trim(), source.Audience, source.Scope, version, body);
        }
    }

    private static IEnumerable<KnowledgeChunk> Split(KnowledgeChapter chapter)
    {
        var body = chapter.Body;
        var start = 0;
        while (start < body.Length)
        {
            var end = Math.Min(start + 600, body.Length);
            if (end < body.Length)
            {
                var searchEnd = Math.Min(end + 2, body.Length);
                var paragraph = body.AsSpan(0, searchEnd).LastIndexOf("\n\n", StringComparison.Ordinal);
                if (paragraph > start + 300) end = paragraph;
            }
            var text = chapter.Title + " / " + chapter.Heading + "\n" + body[start..end].Trim();
            yield return new(chapter, text, Sha256(text));
            if (end == body.Length) yield break;
            start = end - 100;
        }
    }

    private static string Sha256(string text) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(text)));

    private static string Read(string name)
    {
        using var stream = typeof(KnowledgeCatalog).Assembly.GetManifestResourceStream("LibSeat.Knowledge." + name)
            ?? throw new InvalidDataException("Missing catalog resource.");
        using var reader = new StreamReader(stream);
        return reader.ReadToEnd();
    }
}
