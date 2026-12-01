using Stikling.Core.Lights;
using Stikling.Core.Text;

namespace Stikling.Core.Tests;

public class DaylightTests
{
    private static DateOnly D(int y, int m, int d) => new(y, m, d);

    private static void Near(TimeSpan expected, TimeSpan actual, int minutes) =>
        Assert.True(Math.Abs((expected - actual).TotalMinutes) <= minutes, $"expected {expected}, got {actual}");

    [Theory]
    [InlineData(3, 21)]
    [InlineData(6, 21)]
    [InlineData(12, 21)]
    public void The_equator_has_about_twelve_hours_seven(int month, int day) =>
        Near(new TimeSpan(12, 7, 0), Daylight.Length(D(2026, month, day), 0), 3);

    [Fact]
    public void Copenhagen_has_the_known_day_lengths()
    {
        Near(new TimeSpan(7, 0, 0), Daylight.Length(D(2026, 12, 21), 55.68), 5);
        Near(new TimeSpan(17, 35, 0), Daylight.Length(D(2026, 6, 21), 55.68), 5);
    }

    [Fact]
    public void Tromso_has_midnight_sun_and_polar_night()
    {
        Assert.True(Daylight.Today(D(2026, 6, 21), 69.65).MidnightSun);
        Assert.True(Daylight.Today(D(2026, 12, 21), 69.65).PolarNight);
    }

    [Fact]
    public void The_poles_are_the_right_way_round()
    {
        Assert.True(Daylight.Today(D(2026, 6, 21), 90).MidnightSun);
        Assert.True(Daylight.Today(D(2026, 12, 21), 90).PolarNight);
        Assert.True(Daylight.Today(D(2026, 6, 21), -90).PolarNight);
        Assert.True(Daylight.Today(D(2026, 12, 21), -90).MidnightSun);
    }

    [Fact]
    public void Sydney_has_longer_days_in_december_than_in_june() =>
        Assert.True(Daylight.Length(D(2026, 12, 21), -33.87) > Daylight.Length(D(2026, 6, 21), -33.87));

    [Fact]
    public void The_change_from_a_week_ago_follows_the_season()
    {
        Assert.True(Daylight.Today(D(2026, 11, 15), 55.68).MinutesChange < 0);
        Assert.True(Daylight.Today(D(2027, 2, 15), 55.68).MinutesChange > 0);
    }

    [Fact]
    public void The_line_says_less_more_or_the_same()
    {
        Assert.Equal("Daylight 7 h 05 today, 6 minutes less than a week ago.",
            DaylightText.Line(new DaylightToday(new TimeSpan(7, 5, 0), new TimeSpan(7, 11, 0))));
        Assert.Equal("Daylight 7 h 05 today, 1 minute more than a week ago.",
            DaylightText.Line(new DaylightToday(new TimeSpan(7, 5, 0), new TimeSpan(7, 4, 0))));
        Assert.Equal("Daylight 12 h 07 today, about the same as a week ago.",
            DaylightText.Line(new DaylightToday(new TimeSpan(12, 7, 0), new TimeSpan(12, 7, 0))));
        Assert.Equal("The sun doesn't set today.", DaylightText.Line(Daylight.Today(D(2026, 6, 21), 69.65)));
        Assert.Equal("The sun doesn't rise today.", DaylightText.Line(Daylight.Today(D(2026, 12, 21), 69.65)));
    }

    [Fact]
    public void The_city_list_has_valid_latitudes()
    {
        var names = Cities.All.Select(c => c.Name).ToList();
        Assert.Contains("Copenhagen", names);
        Assert.All(Cities.All, c => Assert.InRange(c.Latitude, -90, 90));
    }
}
