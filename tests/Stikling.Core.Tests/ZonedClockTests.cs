using Stikling.Core.Models;

namespace Stikling.Core.Tests;

public class ZonedClockTests
{
    [Fact]
    public void At_2330_utc_on_a_winter_day_today_in_copenhagen_is_the_next_day()
    {
        var utc = new DateTimeOffset(2026, 1, 15, 23, 30, 0, TimeSpan.Zero);
        var clock = new ZonedClock(new FixedTime(utc), TimeZoneInfo.FindSystemTimeZoneById("Europe/Copenhagen"));

        Assert.Equal(new DateOnly(2026, 1, 16), clock.Today());
    }

    [Fact]
    public void The_utc_now_and_the_zone_are_the_ones_given()
    {
        var utc = new DateTimeOffset(2026, 6, 15, 10, 0, 0, TimeSpan.Zero);
        var zone = TimeZoneInfo.FindSystemTimeZoneById("Europe/Copenhagen");
        var clock = new ZonedClock(new FixedTime(utc), zone);

        Assert.Equal(utc, clock.GetUtcNow());
        Assert.Same(zone, clock.LocalTimeZone);
        Assert.Equal(new DateOnly(2026, 6, 15), clock.Today());
    }
}
