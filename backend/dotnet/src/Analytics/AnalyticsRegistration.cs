namespace LibSeat.Api;

internal static class AnalyticsRegistration
{
    internal static void AddLibSeatAnalytics(this IServiceCollection services, IConfiguration configuration, string connectionString)
    {
        var analyticsConnectionString = AnalyticsConnection.GetConnectionString(configuration, connectionString);
        var analyticsSmallSampleThreshold = configuration.GetValue("Analytics:SmallSampleThreshold", 20);

        if (analyticsConnectionString is not null)
            ArgumentOutOfRangeException.ThrowIfLessThan(analyticsSmallSampleThreshold, 1, "Analytics:SmallSampleThreshold");

        services.AddSingleton(provider => new AnalyticsConnection(analyticsConnectionString,
            provider.GetRequiredService<ILogger<AnalyticsConnection>>()));
        services.AddScoped(provider => new AnalyticsService(provider.GetRequiredService<AnalyticsConnection>(),
            provider.GetRequiredService<AuthAccounts>(), provider.GetRequiredService<TimeProvider>(),
            analyticsConnectionString is null ? 20 : analyticsSmallSampleThreshold));
    }
}
