namespace Stikling.Core.Models;

/// <summary>
/// A clock in one time zone, so <c>Today()</c> is the day there while the machine runs in
/// another. The server runs in UTC, and the person's zone is the one their days go by.
/// </summary>
public sealed class ZonedClock(TimeProvider inner, TimeZoneInfo zone) : TimeProvider
{
    public override TimeZoneInfo LocalTimeZone => zone;

    public override DateTimeOffset GetUtcNow() => inner.GetUtcNow();
}
