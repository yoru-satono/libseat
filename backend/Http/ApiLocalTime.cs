using System.Globalization;

namespace LibSeat.Api;

internal static class ApiLocalTime
{
    private static readonly string[] Formats = ["HH:mm", "HH:mm:ss", "HH:mm:ss.FFFFFFF"];

    internal static bool TryParse(string? text, out TimeOnly time)
    {
        if (text is { Length: 17 or 18 } && text[8] == '.' && text[16..].All(char.IsAsciiDigit) &&
            TimeOnly.TryParseExact(text[..16], Formats, CultureInfo.InvariantCulture, DateTimeStyles.None, out time))
        {
            // Preserve a sub-tick fraction at a whole-minute boundary for reservation validation.
            if (time.Ticks % TimeSpan.TicksPerMinute == 0 && text[16..].Any(digit => digit != '0'))
            {
                time = time.Add(TimeSpan.FromTicks(1));
            }

            return true;
        }

        return TimeOnly.TryParseExact(text, Formats, CultureInfo.InvariantCulture, DateTimeStyles.None, out time);
    }
}
