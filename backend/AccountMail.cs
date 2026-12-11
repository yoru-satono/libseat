using MailKit.Net.Smtp;
using MailKit.Security;
using Microsoft.Extensions.Options;
using MimeKit;
using Npgsql;

namespace LibSeat.Api;

internal enum EmailTokenType
{
    ACTIVATION,
    PASSWORD_RESET,
    EMAIL_CHANGE
}

public sealed class MailOptions
{
    public string Host { get; set; } = "smtp.example.com";
    public int Port { get; set; } = 587;
    public string? Username { get; set; }
    public string? Password { get; set; }
    public bool StartTls { get; set; } = true;
    public string From { get; set; } = "noreply@libseat.com";
    public string FrontendBaseUrl { get; set; } = "http://localhost:5173";
    public int TokenExpiryHours { get; set; } = 24;
}

public sealed class AccountMail(IOptions<MailOptions> options, ILogger<AccountMail> logger)
{
    internal int TokenExpiryHours => options.Value.TokenExpiryHours;

    internal async Task<bool> TrySendAsync(EmailTokenType type, string email, string name, string token, bool english,
        CancellationToken cancellationToken)
    {
        var settings = options.Value;
        var (path, subject, instructions) = (type, english) switch
        {
            (EmailTokenType.ACTIVATION, true) => ("/activate", "Activate your LibSeat account", "Use this link to activate your account."),
            (EmailTokenType.PASSWORD_RESET, true) => ("/reset-password", "Reset your LibSeat password", "Use this link to reset your password."),
            (EmailTokenType.EMAIL_CHANGE, true) => ("/email/confirm", "Confirm your new LibSeat email address", "Use this link to confirm your new email address."),
            (EmailTokenType.ACTIVATION, false) => ("/activate", "激活您的图书馆账号", "请点击以下链接激活账号"),
            (EmailTokenType.PASSWORD_RESET, false) => ("/reset-password", "重置图书馆账号密码", "请点击以下链接重置密码"),
            _ => ("/email/confirm", "确认更改图书馆账号邮箱", "请点击以下链接确认新邮箱")
        };

        var link = $"{settings.FrontendBaseUrl.TrimEnd('/')}{path}?token={token}";
        var body = english
            ? $"Hello {name},\n\n{instructions} It expires in {TokenExpiryHours} hours:\n{link}"
            : $"您好 {name}，\n\n{instructions}（有效期 {TokenExpiryHours} 小时）：\n{link}";

        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(TimeSpan.FromSeconds(10));
        try
        {
            using var smtp = new SmtpClient();
            using var message = new MimeMessage();
            message.From.Add(MailboxAddress.Parse(settings.From));
            message.To.Add(new MailboxAddress(string.Empty, email));
            message.Subject = subject;
            message.Body = new TextPart("plain") { Text = body };
            await smtp.ConnectAsync(settings.Host, settings.Port,
                settings.StartTls ? SecureSocketOptions.StartTls : SecureSocketOptions.None, timeout.Token);
            if (!string.IsNullOrEmpty(settings.Username))
                await smtp.AuthenticateAsync(settings.Username, settings.Password ?? string.Empty, timeout.Token);
            await smtp.SendAsync(new SmtpSendRequest(message), timeout.Token);
            return true;
        }
        catch (Exception error) when (!cancellationToken.IsCancellationRequested)
        {
            logger.LogWarning("Account email delivery failed ({ErrorType})", error.GetType().Name);
            return false;
        }
    }
}

public sealed class EmailTokenCleanupWorker(
    NpgsqlDataSource dataSource, TimeProvider clock, ILogger<EmailTokenCleanupWorker> logger) : BackgroundService
{
    private static readonly TimeZoneInfo Shanghai = TimeZoneInfo.FindSystemTimeZoneById("Asia/Shanghai");

    protected override async Task ExecuteAsync(CancellationToken stoppingToken)
    {
        while (!stoppingToken.IsCancellationRequested)
        {
            var now = clock.GetUtcNow();
            await Task.Delay(NextRun(now) - now, clock, stoppingToken);
            try
            {
                await DeleteExpiredAsync(dataSource, clock.GetUtcNow(), stoppingToken);
            }
            catch (Exception error) when (!stoppingToken.IsCancellationRequested)
            {
                logger.LogError(error, "Expired email token cleanup failed");
            }
        }
    }

    internal static DateTimeOffset NextRun(DateTimeOffset now)
    {
        var local = TimeZoneInfo.ConvertTime(now, Shanghai);
        var next = local.Date.AddHours(3);
        if (next <= local.DateTime)
            next = next.AddDays(1);
        return TimeZoneInfo.ConvertTimeToUtc(next, Shanghai);
    }

    internal static async Task<int> DeleteExpiredAsync(NpgsqlDataSource dataSource, DateTimeOffset now,
        CancellationToken cancellationToken)
    {
        await using var command = dataSource.CreateCommand("DELETE FROM email_tokens WHERE expires_at < $1 AND used_at IS NULL");
        command.Parameters.Add(new NpgsqlParameter<DateTimeOffset> { TypedValue = now });
        return await command.ExecuteNonQueryAsync(cancellationToken);
    }
}
