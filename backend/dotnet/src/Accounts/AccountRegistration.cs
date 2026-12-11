namespace LibSeat.Api;

internal static class AccountRegistration
{
    internal static void AddLibSeatAccounts(this IServiceCollection services, IConfiguration configuration)
    {
        services.AddScoped<AccountWorkflow>();
        services.AddSingleton<AccountMail>();
        services.AddOptions<MailOptions>().BindConfiguration("Mail")
            .Validate(options => options.TokenExpiryHours > 0, "Mail:TokenExpiryHours must be positive.")
            .ValidateOnStart();
        if (configuration.GetValue("Mail:CleanupEnabled", true))
        {
            services.AddHostedService<EmailTokenCleanupWorker>();
        }
    }
}
