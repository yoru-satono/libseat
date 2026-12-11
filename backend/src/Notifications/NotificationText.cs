using System.Globalization;
using System.Text.Json;

namespace LibSeat.Api;

internal static class NotificationText
{
    private sealed record Template(string ChineseTitle, string EnglishTitle, string ChineseContent,
        string EnglishContent, params string[] Fields);

    private static readonly Dictionary<string, Template> Templates = new(StringComparer.Ordinal)
    {
        ["RESERVATION_SUCCESS:v1"] = new("预约成功", "Reservation confirmed",
            "您已成功预约 {0} {1} {2}–{3} 的座位 {4}。", "Your reservation at {0} on {1}, {2}–{3} for seat {4} is confirmed.",
            "library", "date", "start", "end", "seat"),
        ["RESERVATION_CANCELLED:v1"] = new("预约已取消", "Reservation canceled",
            "您在 {0} {1} {2}–{3} 的座位 {4} 预约已取消。", "Your reservation at {0} on {1}, {2}–{3} for seat {4} was canceled.",
            "library", "date", "start", "end", "seat"),
        ["ADMIN_CANCELLED:v1"] = new("预约已取消", "Reservation canceled",
            "您的预约已由管理员取消", "An administrator canceled your reservation."),
        ["RENEWAL_SUCCESS:v1"] = new("续约成功", "Reservation extended",
            "您在 {0} {1} 的座位 {2} 已续约至 {3}。", "Your reservation at {0} on {1} for seat {2} was extended to {3}.",
            "library", "date", "seat", "end"),
        ["NO_SHOW_WARNING:v1"] = new("爽约提醒", "Missed reservation",
            "您的预约未在签到窗口内签到，已标记为爽约。", "You did not check in within the allowed window. The reservation was marked as a no-show."),
        ["ACCOUNT_SUSPENDED:v1"] = new("预约权限已暂停", "Reservation privileges suspended",
            "因累计爽约，预约权限暂停至 {0}", "Your reservation privileges are suspended due to repeated no-shows until {0}", "until"),
        ["ACCOUNT_LOCKED:v1"] = new("账号已被锁定", "Account locked",
            "您的账号因连续 {0} 次密码错误已被锁定 {1} 分钟，请稍后重试。",
            "Your account was locked for {0} failed sign-in attempts in a row. Try again in {1} minutes.", "attempts", "minutes"),
        ["WAITLIST_AVAILABLE:v1"] = new("等待的座位已可预约", "A waitlisted seat is available",
            "座位 {0}（{1} {2}–{3}）可预约。请在 5 分钟内确认，不保留座位，以提交成功为准。",
            "Seat {0} is available on {1}, {2}–{3}. Confirm within five minutes. The seat is not held for you.",
            "seat", "date", "start", "end")
    };

    internal static (string Title, string Content) Prepare(string templateId, Dictionary<string, string> arguments, bool english) =>
        Format(templateId, arguments.GetValueOrDefault, english)
        ?? throw new InvalidOperationException($"Invalid arguments for notification template {templateId}.");

    internal static (string Title, string Content) Render(string? templateId, string? json, string title, string content, bool english)
    {
        if (templateId is null || json is null || !Templates.ContainsKey(templateId)) return (title, content);

        try
        {
            using var document = JsonDocument.Parse(json);
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object) return (title, content);

            return Format(templateId, ReadArgument, english) ?? (title, content);

            string? ReadArgument(string key)
            {
                if (!root.TryGetProperty(key, out var element)) return null;
                return element.ValueKind switch
                {
                    JsonValueKind.String => element.GetString(),
                    JsonValueKind.Number or JsonValueKind.True or JsonValueKind.False => element.GetRawText(),
                    _ => null
                };
            }
        }
        catch (JsonException)
        {
            return (title, content);
        }
    }

    private static (string Title, string Content)? Format(string templateId, Func<string, string?> argument, bool english)
    {
        if (!Templates.TryGetValue(templateId, out var template)) return null;
        var values = new object[template.Fields.Length];
        for (var i = 0; i < values.Length; i++)
        {
            if (argument(template.Fields[i]) is not { } value) return null;
            if (templateId == "ACCOUNT_LOCKED:v1")
            {
                if (!int.TryParse(value, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var number)) return null;
                values[i] = number;
            }
            else
            {
                values[i] = value;
            }
        }

        return (english ? template.EnglishTitle : template.ChineseTitle,
            string.Format(CultureInfo.InvariantCulture, english ? template.EnglishContent : template.ChineseContent, values));
    }
}
