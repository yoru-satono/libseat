using System.Globalization;

namespace LibSeat.Api;

internal static class ApiQuery
{
    internal const string InvalidPageMessage = "page >= 1, 1 <= pageSize <= 100";

    internal static bool ValidPage(int page, int size) => page >= 1 && size is >= 1 and <= 100;

    internal static bool TryId(string? value, out Guid id) =>
        Guid.TryParseExact(value, "D", out id) && value?.Length == 36;

    internal static bool TryOptionalDate(string? value, out DateOnly? date)
    {
        date = null;
        if (value is null) return true;
        if (!DateOnly.TryParseExact(value, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var parsed)) return false;
        date = parsed;
        return true;
    }

    internal static bool TryOptionalBoolean(string? value, out bool? parsed)
    {
        parsed = value?.Trim().ToLowerInvariant() switch
        {
            "true" or "on" or "yes" or "1" => true,
            "false" or "off" or "no" or "0" => false,
            _ => null
        };
        return string.IsNullOrWhiteSpace(value) || parsed.HasValue;
    }
}
