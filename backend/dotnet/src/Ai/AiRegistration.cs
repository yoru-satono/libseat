namespace LibSeat.Api;

internal static class AiRegistration
{
    internal static void AddLibSeatAi(this IServiceCollection services, IConfiguration configuration)
    {
        var aiSettings = AiSettings.Load(configuration);
        var knowledgeSettings = KnowledgeSettings.Load(configuration);

        services.AddSingleton(aiSettings);
        services.AddSingleton<AiConversations>();
        services.AddScoped<AiQueryTools>();
        services.AddScoped<AiActionService>();
        services.AddScoped<AiAnalyticsTools>();
        services.AddScoped<AiReportService>();
        services.AddSingleton<AiReportStore>();
        services.AddSingleton<AiReportWorker>();
        services.AddHostedService(provider => provider.GetRequiredService<AiReportWorker>());
        services.AddScoped<AiChatService>();
        services.AddHttpClient("knowledge", client => client.Timeout = Timeout.InfiniteTimeSpan)
            .ConfigurePrimaryHttpMessageHandler(() => new HttpClientHandler { AllowAutoRedirect = false })
            .RemoveAllLoggers();
        services.AddSingleton(provider => new KnowledgeService(knowledgeSettings,
            provider.GetRequiredService<IHttpClientFactory>().CreateClient("knowledge"), provider.GetRequiredService<TimeProvider>(),
            provider.GetRequiredService<ILogger<KnowledgeService>>()));
        services.AddHttpClient<AiModelClient>(client => client.Timeout = Timeout.InfiniteTimeSpan)
            .ConfigurePrimaryHttpMessageHandler(() => new HttpClientHandler { AllowAutoRedirect = false })
            .RemoveAllLoggers();
    }
}
