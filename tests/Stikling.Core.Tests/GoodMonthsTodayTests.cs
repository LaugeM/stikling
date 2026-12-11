using Stikling.Core.Models;

using Stikling.Core.Plants;

using Stikling.Core.Settings;

using Stikling.Core.Today;

namespace Stikling.Core.Tests;

/// <summary>The good months line on Today: on the first of the month when the switch is on, and never counted as due.</summary>
public class GoodMonthsTodayTests
{
    private static readonly DateOnly First = new(2026, 11, 1);
    private static readonly TimeProvider Time = new FixedTime(new DateTimeOffset(2026, 11, 1, 12, 0, 0, TimeSpan.Zero));

    private readonly List<Plant> plants = [];
    private bool goodMonthsLine;
    private DateOnly? easyDay;

    private TodaySections Sections(DateOnly day) => TodaySections.For(new TodayData
    {
        Plants = plants,
        Settings = new UserSettings { GoodMonthsLine = goodMonthsLine, EasyDay = easyDay }
    }, day, Time);

    private void Repottable()
    {
        var plant = new Plant { Nickname = "Repottable" };
        GoodMonths.Set(plant, GoodMonthKind.Repotting, [11, 12]);
        plants.Add(plant);
    }

    [Fact]
    public void On_the_first_with_the_switch_on_it_lists_each_kind_with_its_count()
    {
        Repottable();
        goodMonthsLine = true;

        var line = Assert.Single(Sections(First).GoodMonthsNow);

        Assert.Equal(GoodMonthKind.Repotting, line.Kind);
        Assert.Equal(1, line.Plants);
    }

    [Fact]
    public void Not_on_the_second_of_the_month()
    {
        Repottable();
        goodMonthsLine = true;

        Assert.Empty(Sections(First.AddDays(1)).GoodMonthsNow);
    }

    [Fact]
    public void Not_when_the_switch_is_off()
    {
        Repottable();
        goodMonthsLine = false;

        Assert.Empty(Sections(First).GoodMonthsNow);
    }

    [Fact]
    public void Not_on_an_easy_day()
    {
        Repottable();
        goodMonthsLine = true;
        easyDay = First;

        var shown = Sections(First).Shown();

        Assert.True(shown.IsEasyDay);
        Assert.Empty(shown.GoodMonthsNow);
    }

    [Fact]
    public void DueCount_is_the_same_whether_the_line_is_on_or_off()
    {
        Repottable();
        goodMonthsLine = true;
        var withLine = Sections(First).DueCount;
        goodMonthsLine = false;
        var withoutLine = Sections(First).DueCount;

        Assert.Equal(withoutLine, withLine);
    }
}
