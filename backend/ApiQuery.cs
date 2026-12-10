namespace LibSeat.Api;

internal static class ApiQuery
{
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
