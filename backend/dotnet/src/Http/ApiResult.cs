using Microsoft.Net.Http.Headers;
using System.Text.Json.Serialization;

namespace LibSeat.Api;

public sealed record ApiResult<T>(string Code, string Message, T? Data) where T : class
{
    public DateTimeOffset Timestamp { get; } = DateTimeOffset.UtcNow;

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public FieldIssue[]? FieldErrors { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Reason { get; init; }

    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public IReadOnlyDictionary<string, object>? Details { get; init; }

    public static ApiResult<T> Success(T? data) => new("00000", "success", data);

    public static ApiResult<T> InvalidFormat(HttpRequest request) =>
        Failure("A0402", ApiLanguage.PreferEnglish(request) ? "Invalid request format" : "参数格式错误");

    public static ApiResult<T> Failure(string code, string message) => new(code, message, null);

    public static ApiResult<T> MissingFields(HttpRequest request, IEnumerable<string> fields, bool notBlank = true)
    {
        var english = ApiLanguage.PreferEnglish(request);
        var message = notBlank
            ? (english ? "must not be blank" : "不能为空白")
            : (english ? "must not be null" : "不能为空");
        var errors = fields.Select(field => new FieldIssue(field, "REQUIRED", message)).ToArray();
        return Failure("A0400", string.Join("; ", errors.Select(error => error.Message))) with { FieldErrors = errors };
    }

    public static ApiResult<T> AuthFailure(string code, HttpRequest request) =>
        AuthFailure(code, ApiLanguage.PreferEnglish(request));

    public static ApiResult<T> AuthFailure(string code, bool preferEnglish)
    {
        var (chinese, english) = code switch
        {
            "A0100" => ("未登录", "Sign in required"),
            "A0201" => ("Token 已过期", "Token expired"),
            "A0202" => ("Token 无效", "Invalid token"),
            "A0301" => ("无权限访问该资源", "You do not have access to this resource"),
            "A0600" => ("账号或密码错误", "Invalid student or staff ID or password"),
            "A0601" => ("账号已锁定，请稍后重试", "Your account is locked. Try again later."),
            "A0602" => ("账号已暂停预约权限", "Your reservation privileges are suspended"),
            "A0603" => ("账号未激活", "Your account is inactive"),
            _ => throw new ArgumentOutOfRangeException(nameof(code))
        };
        return Failure(code, preferEnglish ? english : chinese);
    }
}

public sealed record FieldIssue(string Field, string Reason, string Message)
{
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public IReadOnlyDictionary<string, object>? Details { get; init; }
}

internal static class ApiLanguage
{
    internal static bool PreferEnglish(HttpRequest request)
    {
        if (!StringWithQualityHeaderValue.TryParseStrictList([request.Headers.AcceptLanguage.ToString()], out var ranges))
        {
            return false;
        }

        foreach (var range in ranges.OrderByDescending(range => range.Quality ?? 1))
        {
            if (range.Quality == 0)
            {
                continue;
            }

            var language = range.Value.ToString().Split('-', 2)[0];
            if (language.Equals("en", StringComparison.OrdinalIgnoreCase))
            {
                return true;
            }

            if (language.Equals("zh", StringComparison.OrdinalIgnoreCase))
            {
                return false;
            }
        }

        return false;
    }
}
