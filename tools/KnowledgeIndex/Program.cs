using System.Text.Json;
using LibSeat.Api;
using Microsoft.Extensions.Configuration;
using Npgsql;

if (args is not (["sync"] or ["rebuild"]))
{
    Console.Error.WriteLine("Usage: KnowledgeIndex sync|rebuild");
    return 2;
}

using var cancellation = new CancellationTokenSource();
Console.CancelKeyPress += (_, e) =>
{
    e.Cancel = true;
    cancellation.Cancel();
};

try
{
    var config = new ConfigurationBuilder().AddEnvironmentVariables().Build();
    var settings = KnowledgeSettings.Load(config, writer: true)!;
    await using var database = NpgsqlDataSource.Create(settings.Connection);
    using var http = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromMinutes(1) };
    var publisher = new KnowledgePublisher(database, new KnowledgeEmbedding(http, settings));
    var result = await publisher.PublishAsync(KnowledgeCatalog.Load(), rebuild: args[0] == "rebuild", cancellation.Token);
    Console.WriteLine(JsonSerializer.Serialize(result, AiText.Wire));
    return 0;
}
catch (Exception error) when (error is InvalidOperationException or InvalidDataException)
{
    Console.Error.WriteLine(error.Message);
    return 1;
}
catch (Exception error)
{
    Console.Error.WriteLine($"Knowledge publication failed ({error.GetType().Name}).");
    return 1;
}
