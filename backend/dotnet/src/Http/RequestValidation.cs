using System.Diagnostics.CodeAnalysis;
using System.Globalization;
using System.Text.RegularExpressions;

namespace LibSeat.Api;

public sealed record RegisterAccountRequest(string? UserNo, string? RealName, string? Password, string? Email,
    string? Phone, string? Department);

public sealed record AccountTokenRequest(string? Token);
public sealed record PasswordResetRequest(string? Token, string? NewPassword);
public sealed record PasswordResetEmailRequest(string? Email);
public sealed record UpdateProfileRequest(string? Email, string? Phone, string? PreferredLocale, string? OldPassword,
    string? NewPassword);
public sealed record CreateChangeRequest(string? FieldName, string? NewValue);

internal sealed partial class RequestValidation(bool english)
{
    private readonly List<FieldIssue> errors = [];

    internal ApiResult<T>? Result<T>() where T : class => errors.Count == 0
        ? null
        : ApiResult<T>.Failure("A0400", string.Join("; ", errors.Select(error => error.Message))) with { FieldErrors = [.. errors] };

    internal void Required(string field, string? value)
    {
        if (IsBlank(value))
            errors.Add(new FieldIssue(field, "REQUIRED", english ? "must not be blank" : "不能为空白"));
    }

    internal void NotNull(string field, object? value)
    {
        if (value is null)
            errors.Add(new FieldIssue(field, "REQUIRED", english ? "must not be null" : "不能为空"));
    }

    internal void Range(string field, short? value, short min, short? max = null)
    {
        NotNull(field, value);
        if (value < min)
            InvalidValue(field, $"must be greater than or equal to {min}", $"不得小于 {min}");
        if (value > max)
            InvalidValue(field, $"must be less than or equal to {max}", $"不得大于 {max}");
    }

    internal void InvalidValue(string field, string englishMessage, string chineseMessage) =>
        errors.Add(new FieldIssue(field, "INVALID_VALUE", english ? englishMessage : chineseMessage));

    internal static bool IsBlank([NotNullWhen(false)] string? value) => value is null || value.All(character =>
        character is >= '\t' and <= '\r' or >= '\u001C' and <= ' ' or '\u1680' or
        >= '\u2000' and <= '\u2006' or >= '\u2008' and <= '\u200A' or
        '\u2028' or '\u2029' or '\u205F' or '\u3000');

    internal void Size(string field, string? value, int max, int min = 0)
    {
        if (value is not null && (value.Length < min || value.Length > max))
            errors.Add(new FieldIssue(field, "SIZE_OUT_OF_RANGE",
                english ? $"size must be between {min} and {max}" : $"长度必须在 {min} 到 {max} 之间")
                { Details = new Dictionary<string, object> { ["minLength"] = min, ["maxLength"] = max } });
    }

    internal void Password(string field, string? value)
    {
        Size(field, value, 100, 8);
        if (value is not null && !PasswordPattern().IsMatch(value))
            errors.Add(new FieldIssue(field, "INVALID_FORMAT",
                english ? "Password must contain letters and numbers" : "密码必须包含字母和数字"));
    }

    internal void Locale(string? value)
    {
        if (value is not (null or "zh-CN" or "en-US"))
            errors.Add(new FieldIssue("preferredLocale", "INVALID_FORMAT",
                english ? "Choose zh-CN or en-US." : "界面语言必须为 zh-CN 或 en-US"));
    }

    internal void Email(string? value)
    {
        if (!string.IsNullOrEmpty(value) && !IsEmail(value))
            errors.Add(new FieldIssue("email", "INVALID_FORMAT",
                english ? "must be a well-formed email address" : "请输入有效的邮箱地址"));
    }

    private static bool IsEmail(string value)
    {
        var at = value.LastIndexOf('@');
        if (at is < 1 or > 64 || !LocalPartPattern().IsMatch(value[..at]))
            return false;

        var domain = value[(at + 1)..];
        if (domain.StartsWith('[') && domain.EndsWith(']'))
        {
            var literal = domain[1..^1];
            return literal.StartsWith("IPv6:", StringComparison.OrdinalIgnoreCase)
                ? System.Net.IPAddress.TryParse(literal[5..], out var address)
                    && address.AddressFamily == System.Net.Sockets.AddressFamily.InterNetworkV6
                : Ipv4LiteralPattern().IsMatch(literal);
        }

        if (!DomainPattern().IsMatch(domain)) return false;
        try
        {
            return new IdnMapping().GetAscii(domain).Length <= 255;
        }
        catch (ArgumentException)
        {
            return false;
        }
    }

    [GeneratedRegex(@"\A(?=.*[A-Za-z])(?=.*[0-9])[^\r\n\u0085\u2028\u2029]+\z")]
    private static partial Regex PasswordPattern();

    private const string LocalAtom = """(?:[a-zA-Z0-9!#$%&'*+/=?^_`{|}~\u0080-\uFFFF-]+|"(?:[a-zA-Z0-9!#$%&'*.(),<>\[\]:; @+/=?^_`{|}~\u0080-\uFFFF-]|\\[\\"])+")""";
    private const string DomainAtom = """[a-zA-Z0-9!#$%&'*+/=?^_`{|}~\u0080-\uFFFF]""";
    private const string DomainLabel = DomainAtom + "+(?:-+" + DomainAtom + "+)*";

    [GeneratedRegex(@"\A" + LocalAtom + @"(?:\." + LocalAtom + @")*\z")]
    private static partial Regex LocalPartPattern();

    [GeneratedRegex(@"\A" + DomainLabel + @"(?:\." + DomainLabel + @")*\z", RegexOptions.NonBacktracking)]
    private static partial Regex DomainPattern();

    [GeneratedRegex(@"\A[0-9]{1,3}(?:\.[0-9]{1,3}){3}\z")]
    private static partial Regex Ipv4LiteralPattern();
}
