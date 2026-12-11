using LibSeat.Api;
using Microsoft.AspNetCore.Mvc;
using Npgsql;

var builder = WebApplication.CreateBuilder(args);
var connectionString = builder.Configuration.GetConnectionString("LibSeat")
    ?? throw new InvalidOperationException("Set ConnectionStrings__LibSeat to the LibSeat database connection string.");
var analyticsConnectionString = AnalyticsConnection.GetConnectionString(builder.Configuration, connectionString);
var analyticsSmallSampleThreshold = builder.Configuration.GetValue("Analytics:SmallSampleThreshold", 20);
var aiSettings = AiSettings.Load(builder.Configuration);
var knowledgeSettings = KnowledgeSettings.Load(builder.Configuration);
if (analyticsConnectionString is not null)
    ArgumentOutOfRangeException.ThrowIfLessThan(analyticsSmallSampleThreshold, 1, "Analytics:SmallSampleThreshold");

builder.Services.AddSingleton(_ => NpgsqlDataSource.Create(connectionString));
builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddSingleton(services => new AnalyticsConnection(analyticsConnectionString,
    services.GetRequiredService<ILogger<AnalyticsConnection>>()));
builder.Services.AddScoped(services => new AnalyticsService(services.GetRequiredService<AnalyticsConnection>(),
    services.GetRequiredService<AuthAccounts>(), services.GetRequiredService<TimeProvider>(),
    analyticsConnectionString is null ? 20 : analyticsSmallSampleThreshold));
builder.Services.AddScoped<ReservationService>();
builder.Services.AddScoped<NotificationService>();
builder.Services.AddScoped<AccountWorkflow>();
builder.Services.AddScoped<LibraryCatalog>();
builder.Services.AddSingleton(aiSettings);
builder.Services.AddSingleton<AiConversations>();
builder.Services.AddScoped<AiQueryTools>();
builder.Services.AddScoped<AiActionService>();
builder.Services.AddScoped<AiAnalyticsTools>();
builder.Services.AddScoped<AiReportService>();
builder.Services.AddSingleton<AiReportStore>();
builder.Services.AddSingleton<AiReportWorker>();
builder.Services.AddHostedService(services => services.GetRequiredService<AiReportWorker>());
builder.Services.AddScoped<AiChatService>();
builder.Services.AddHttpClient("knowledge", client => client.Timeout = Timeout.InfiniteTimeSpan)
    .ConfigurePrimaryHttpMessageHandler(() => new HttpClientHandler { AllowAutoRedirect = false })
    .RemoveAllLoggers();
builder.Services.AddSingleton(services => new KnowledgeService(knowledgeSettings,
    services.GetRequiredService<IHttpClientFactory>().CreateClient("knowledge"), services.GetRequiredService<TimeProvider>(),
    services.GetRequiredService<ILogger<KnowledgeService>>()));
builder.Services.AddHttpClient<AiModelClient>(client => client.Timeout = Timeout.InfiniteTimeSpan)
    .ConfigurePrimaryHttpMessageHandler(() => new HttpClientHandler { AllowAutoRedirect = false })
    .RemoveAllLoggers();
builder.Services.AddSingleton<AccountMail>();
builder.Services.AddOptions<MailOptions>().BindConfiguration("Mail")
    .Validate(options => options.TokenExpiryHours > 0, "Mail:TokenExpiryHours must be positive.")
    .ValidateOnStart();
if (builder.Configuration.GetValue("Mail:CleanupEnabled", true))
{
    builder.Services.AddHostedService<EmailTokenCleanupWorker>();
}
if (builder.Configuration.GetValue("Reservations:ExpiryEnabled", true) || builder.Configuration.GetValue("Waitlists:ExpiryEnabled", true))
{
    builder.Services.AddHostedService<ReservationExpiryWorker>();
}
builder.Services.AddLibSeatAuthentication(builder.Configuration);
builder.Services.AddControllers().ConfigureApiBehaviorOptions(options =>
{
    options.InvalidModelStateResponseFactory = context =>
        new OkObjectResult(ApiResult<object>.InvalidFormat(context.HttpContext.Request));
});

var app = builder.Build();
app.UseExceptionHandler(errorApp => errorApp.Run(async context =>
{
    var english = ApiLanguage.PreferEnglish(context.Request);
    context.Response.StatusCode = StatusCodes.Status200OK;
    await context.Response.WriteAsJsonAsync(ApiResult<object>.Failure(
        "C0001", english ? "Internal server error" : "服务器内部错误"), context.RequestAborted);
}));
app.UseAuthentication();
app.UseAuthorization();
app.MapControllers();
app.Run();
