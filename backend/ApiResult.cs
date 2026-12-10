using Microsoft.Net.Http.Headers;

namespace LibSeat.Api;

public sealed record ApiResult<T>(string Code, string Message, T? Data) where T : class
{
    public DateTimeOffset Timestamp { get; } = DateTimeOffset.UtcNow;

    public static ApiResult<T> Success(T data) => new("00000", "success", data);

    public static ApiResult<T> InvalidFormat(HttpRequest request) =>
        Failure("A0402", ApiLanguage.PreferEnglish(request) ? "Invalid request format" : "参数格式错误");

    public static ApiResult<T> Failure(string code, string message) => new(code, message, null);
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
