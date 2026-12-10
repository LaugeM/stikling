namespace Stikling.Core.Lights;

/// <summary>How long the day is today and how that compares with a week ago.</summary>
public sealed record DaylightToday(TimeSpan Length, TimeSpan WeekAgo)
{
    /// <summary>The sun stays up all day.</summary>
    public bool MidnightSun => Length >= TimeSpan.FromHours(24);

    /// <summary>The sun doesn't rise.</summary>
    public bool PolarNight => Length == TimeSpan.Zero;

    /// <summary>The change from a week ago in whole minutes: negative when the day is shorter.</summary>
    public int MinutesChange => (int)Math.Round((Length - WeekAgo).TotalMinutes, MidpointRounding.AwayFromZero);
}

/// <summary>
/// The length of the day for a latitude, worked out on the device with the sunrise equation. No data
/// file and no connection. The longitude is taken as 0, since the length of the day hardly depends on it.
/// </summary>
public static class Daylight
{
    /// <summary>A day shorter than this counts as winter light, in hours.</summary>
    public const double WinterBelowHours = 10.5;

    /// <summary>The length of the day at local noon of the given day, for a latitude in degrees (north positive).</summary>
    public static TimeSpan Length(DateOnly day, double latitude)
    {
        var phi = Math.Clamp(latitude, -90, 90) * Math.PI / 180;

        // Julian day at noon, counted from 2000-01-01 12:00
        var n = day.DayNumber - new DateOnly(2000, 1, 1).DayNumber + 0.0008;

        var m = Mod(357.5291 + 0.98560028 * n, 360);
        var mRad = m * Math.PI / 180;
        var c = 1.9148 * Math.Sin(mRad) + 0.0200 * Math.Sin(2 * mRad) + 0.0003 * Math.Sin(3 * mRad);
        var lambda = Mod(m + c + 180 + 102.9372, 360) * Math.PI / 180;
        var sinDelta = Math.Sin(lambda) * Math.Sin(23.4397 * Math.PI / 180);
        var cosDelta = Math.Sqrt(1 - sinDelta * sinDelta);

        var top = Math.Sin(-0.833 * Math.PI / 180) - Math.Sin(phi) * sinDelta;
        var bottom = Math.Cos(phi) * cosDelta;

        // At the poles the bottom is 0, so the sign of the top decides
        if (bottom < 1e-12)
            return top < 0 ? TimeSpan.FromHours(24) : TimeSpan.Zero;

        var cosOmega = top / bottom;
        if (cosOmega <= -1)
            return TimeSpan.FromHours(24);
        if (cosOmega >= 1)
            return TimeSpan.Zero;

        return TimeSpan.FromHours(2 * Math.Acos(cosOmega) * 180 / Math.PI / 15);
    }

    /// <summary>Today's day length and the one a week before.</summary>
    public static DaylightToday Today(DateOnly day, double latitude) =>
        new(Length(day, latitude), Length(day.AddDays(-7), latitude));

    private static double Mod(double value, double by) => ((value % by) + by) % by;
}
