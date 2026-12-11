using LibSeat.Api;
using Microsoft.AspNetCore.Mvc;
using Npgsql;

var builder = WebApplication.CreateBuilder(args);
var connectionString = builder.Configuration.GetConnectionString("LibSeat")
    ?? throw new InvalidOperationException("Set ConnectionStrings__LibSeat to the LibSeat database connection string.");

builder.Services.AddSingleton(_ => NpgsqlDataSource.Create(connectionString));
builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddLibSeatAnalytics(builder.Configuration, connectionString);
builder.Services.AddScoped<NotificationService>();
builder.Services.AddScoped<LibraryCatalog>();
builder.Services.AddLibSeatAi(builder.Configuration);
builder.Services.AddLibSeatAccounts(builder.Configuration);
builder.Services.AddLibSeatReservations(builder.Configuration);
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
