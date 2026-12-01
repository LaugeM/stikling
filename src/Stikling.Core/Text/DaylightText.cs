using Stikling.Core.Lights;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Text;

/// <summary>The line about today's daylight hours, shown on a room's grow lights and in the short days note.</summary>
public static class DaylightText
{
    /// <summary>"Daylight 7 h 05 today, 6 minutes less than a week ago." or the line for midnight sun and polar night.</summary>
    public static string Line(DaylightToday daylight)
    {
        if (daylight.MidnightSun)
            return Strings.Light.SunNeverSets;
        if (daylight.PolarNight)
            return Strings.Light.SunNeverRises;

        var length = Duration(daylight.Length);
        var change = daylight.MinutesChange;
        if (change == 0)
            return F(Strings.Light.DaylightSame, length);

        var minutes = Plural.Of(Math.Abs(change), Strings.Light.DaylightMinutes_One, Strings.Light.DaylightMinutes_Other);
        return F(change < 0 ? Strings.Light.DaylightLess : Strings.Light.DaylightMore, length, minutes);
    }

    /// <summary>A length of time as hours and minutes, like "7 h 05".</summary>
    public static string Duration(TimeSpan length)
    {
        var total = (int)Math.Round(length.TotalMinutes, MidpointRounding.AwayFromZero);
        return F(Strings.Light.DaylightHours, total / 60, (total % 60).ToString("00"));
    }
}
