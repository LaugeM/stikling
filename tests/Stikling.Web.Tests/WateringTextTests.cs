using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Today;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class WateringTextTests
{
    private static readonly DateOnly Today = new(2026, 4, 20);

    private static WateringDue Due(WateringGuess guess) =>
        new(new Plant { Nickname = "Monstera" }, guess, true, Today, false);

    [Fact]
    public void RowShort_says_the_meter_reading_when_the_plant_has_one()
    {
        var guess = new WateringGuess(WateringForm.TopWatered, WateringMode.Meter, Today.AddDays(-9), 9, 7, 4, 0,
            Today.AddDays(-3), new MoistureReading(4, Today.AddDays(-1), 1), false, false);

        Assert.Equal("reading 4", WateringText.RowShort(Due(guess), Today));
    }

    [Fact]
    public void RowShort_says_to_check_with_the_meter_when_the_plant_has_no_reading()
    {
        var guess = new WateringGuess(WateringForm.TopWatered, WateringMode.Meter, Today.AddDays(-9), 9, 7, 4, 0,
            Today.AddDays(-3), null, false, false);

        Assert.Equal("check with the meter", WateringText.RowShort(Due(guess), Today));
    }

    [Fact]
    public void RowShort_says_the_days_since_the_last_watering_otherwise()
    {
        var guess = new WateringGuess(WateringForm.TopWatered, WateringMode.Interval, Today.AddDays(-9), 9, 7, 4, 0,
            null, null, false, false);

        Assert.Equal(Labels.DaysAgo(9), WateringText.RowShort(Due(guess), Today));
        Assert.Equal("9 days ago", WateringText.RowShort(Due(guess), Today));
    }

    [Fact]
    public void RowShort_says_today_for_a_plant_watered_today()
    {
        var guess = new WateringGuess(WateringForm.Reservoir, WateringMode.Interval, Today, 0, 7, 4, 0,
            null, null, false, false);

        Assert.Equal("today", WateringText.RowShort(Due(guess), Today));
    }
}
