using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;
using Stikling.Core.Today;

namespace Stikling.Core.Tests;

public class FrostDatesTests
{
    private readonly Place balcony = new() { Name = "Balcony", Outdoors = true };
    private readonly Place living = new() { Name = "Living room" };
    private static DateOnly D(int y, int m, int d) => new(y, m, d);

    private Places All => new([balcony, living]);

    private static DateOnly Local(DateTimeOffset t) => DateOnly.FromDateTime(t.UtcDateTime);

    private static TimelineEntry MovedIn(Plant plant, DateOnly day)
    {
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant, SubjectId = plant.Id, Kind = TimelineKind.Change,
            OccurredAt = new DateTimeOffset(day.ToDateTime(new TimeOnly(12, 0)), TimeSpan.Zero)
        };
        HistoryText.Set(entry, [HistoryText.Line("MovedFromTo", HistoryArg.Of("Balcony"), HistoryArg.Of("Living room"))]);
        return entry;
    }

    [Theory]
    [InlineData("10-15", 10, 15)]
    [InlineData("02-29", 2, 29)]
    public void A_stored_date_reads_back(string stored, int month, int day)
    {
        Assert.Equal((month, day), FrostDates.Read(stored));
        Assert.Equal(stored, FrostDates.Store(month, day));
    }

    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("13-01")]
    [InlineData("02-30")]
    [InlineData("soon")]
    public void A_date_that_cannot_be_read_is_none(string? stored) => Assert.Null(FrostDates.Read(stored));

    [Fact]
    public void Changing_month_keeps_the_day_within_the_month() => Assert.Equal("02-29", FrostDates.Store(2, 31));

    [Theory]
    [InlineData(2026, 10, 7, false)]
    [InlineData(2026, 10, 8, true)]
    [InlineData(2026, 10, 29, true)]
    [InlineData(2026, 10, 30, false)]
    public void Bring_in_shows_from_a_week_before_to_two_weeks_after(int y, int m, int d, bool shows) =>
        Assert.Equal(shows, FrostDates.FirstAround("10-15", D(y, m, d)) is not null);

    [Fact]
    public void A_frost_date_in_January_shows_in_December() =>
        Assert.Equal(D(2027, 1, 3), FrostDates.FirstAround("01-03", D(2026, 12, 30)));

    [Fact]
    public void The_29th_of_February_counts_as_the_28th_in_other_years() =>
        Assert.Equal(D(2027, 2, 28), FrostDates.FirstAround("02-29", D(2027, 2, 25)));

    [Fact]
    public void Plants_that_take_no_frost_come_first_and_the_ones_indoors_are_left_out()
    {
        Plant P(string name, Place place, decimal? lowest) => new() { Nickname = name, PlaceId = place.Id, LowestTemperature = lowest };
        var list = FrostDates.BringIn(
            [P("Hardy", balcony, -5), P("Any", balcony, null), P("Cool", balcony, 5), P("Warm", balcony, 12), P("In", living, 12)],
            All, "10-15", D(2026, 10, 10), PutOffs.Empty());

        Assert.Equal(["Warm", "Cool", "Any", "Hardy"], list.Select(p => p.Nickname));
    }

    [Fact]
    public void Nothing_shows_without_a_date_in_a_frost_free_place_or_once_put_off()
    {
        var plant = new Plant { Nickname = "Out", PlaceId = balcony.Id };
        var day = D(2026, 10, 10);
        Assert.Empty(FrostDates.BringIn([plant], All, null, day, PutOffs.Empty()));

        var putOffs = PutOffs.Empty();
        putOffs.PutOff(FrostDates.BringInKey(D(2026, 10, 15)), FrostDates.BringInEnds(D(2026, 10, 15)));
        Assert.Empty(FrostDates.BringIn([plant], All, "10-15", D(2026, 10, 29), putOffs));
        Assert.Single(FrostDates.BringIn([plant], All, "10-15", D(2027, 10, 10), putOffs));

        balcony.FrostFree = true;
        Assert.Empty(FrostDates.BringIn([plant], All, "10-15", day, PutOffs.Empty()));
    }

    [Fact]
    public void Put_out_lists_what_came_in_since_the_last_spring()
    {
        Plant Inside(string name) => new() { Nickname = name, PlaceId = living.Id, CreatedAt = new(2024, 1, 1, 0, 0, 0, TimeSpan.Zero) };
        Plant lastYear = Inside("Last year"), longAgo = Inside("Long ago"), never = Inside("Never"), thisWeek = Inside("This week");
        var list = FrostDates.PutOut([lastYear, longAgo, never, thisWeek],
            [MovedIn(lastYear, D(2026, 10, 10)), MovedIn(longAgo, D(2025, 10, 10)), MovedIn(thisWeek, D(2027, 5, 14))],
            All, "05-10", D(2027, 5, 15), PutOffs.Empty(), Local);

        Assert.Equal(["Last year"], list.Select(p => p.Nickname));
    }

    [Theory]
    [InlineData(10, false)]
    [InlineData(11, true)]
    public void Put_out_starts_the_day_after_the_last_frost(int day, bool shows) =>
        Assert.Equal(shows, FrostDates.LastAround("05-10", D(2027, 5, day)) is not null);

    [Fact]
    public void Today_counts_the_list_once_and_an_easy_day_leaves_it_out()
    {
        var data = new TodayData
        {
            Plants = [new Plant { Nickname = "Out", PlaceId = balcony.Id }, new Plant { Nickname = "Out too", PlaceId = balcony.Id }],
            Places = All,
            Settings = new UserSettings { FirstFrost = "10-15" }
        };
        var time = new FixedTime(new DateTimeOffset(2026, 10, 10, 12, 0, 0, TimeSpan.Zero));
        var sections = TodaySections.For(data, D(2026, 10, 10), time);

        Assert.Equal(2, sections.BringInNow.Count);
        Assert.Equal(1, sections.DueCount);
        Assert.Empty(sections.EasyDayOnly().BringInNow);
    }
}
