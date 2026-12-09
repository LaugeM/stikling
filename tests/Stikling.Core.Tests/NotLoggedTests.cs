using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests;

/// <summary>A stretch not logged: what it leaves out of the watering guess, and saving, changing and removing it.</summary>
public class NotLoggedTests
{
    private static readonly DateTimeOffset Now = new(2026, 12, 9, 12, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 12, 9);
    private static readonly FixedTime Time = new(Now);

    private static DateOnly Ago(int days) => Today.AddDays(-days);

    private static List<CareLog> Waterings(Plant plant, params int[] daysAgo) =>
        [.. daysAgo.Select(d => new CareLog { PlantId = plant.Id, Kind = CareKind.Watered, OccurredOn = Ago(d) })];

    private static WateringGuess Guess(Plant plant, List<CareLog> logs) =>
        WateringGuess.Of(plant, logs, [], WateringForm.TopWatered, false, Hemisphere.Northern, Today, null, [], Time);

    private static (PlantService Service, FakePlantRepository Plants) Service()
    {
        var plants = new FakePlantRepository();
        return (new PlantService(plants, new FakeTimelineRepository(), Time), plants);
    }

    [Fact]
    public void A_gap_across_the_stretch_is_left_out_and_the_ones_before_still_count()
    {
        // Weekly, then nothing logged for a month
        var plant = new Plant { Nickname = "Monstera", NotLogged = [new(Ago(34), Today)] };
        var logs = Waterings(plant, 55, 48, 41, 34, 0);

        Assert.Equal([(Ago(55), 7), (Ago(48), 7), (Ago(41), 7)], WateringGuess.Gaps(plant, logs, []));
    }

    [Fact]
    public void A_watering_logged_inside_the_stretch_does_not_bring_the_gaps_back()
    {
        var plant = new Plant { Nickname = "Monstera", NotLogged = [new(Ago(34), Ago(1))] };
        var logs = Waterings(plant, 55, 48, 41, 34, 20, 0);

        Assert.Equal([(Ago(55), 7), (Ago(48), 7), (Ago(41), 7)], WateringGuess.Gaps(plant, logs, []));
    }

    [Fact]
    public void Gaps_that_only_touch_the_stretch_count()
    {
        var plant = new Plant { Nickname = "Monstera", NotLogged = [new(Ago(20), Ago(10))] };
        var logs = Waterings(plant, 27, 20, 10, 3);

        Assert.Equal([(Ago(27), 7), (Ago(10), 7)], WateringGuess.Gaps(plant, logs, []));
    }

    [Fact]
    public void The_guess_keeps_its_pace_and_says_the_plant_is_worth_a_look_now()
    {
        var plant = new Plant { Nickname = "Monstera" };
        var logs = Waterings(plant, 55, 48, 41, 34);
        plant.NotLogged = [new(Ago(34), Today)];

        var guess = Guess(plant, logs);

        Assert.Equal(WateringMode.Interval, guess.Mode);
        Assert.Equal(7, guess.UsualDays);
        Assert.True(guess.CheckOn <= Today);
    }

    [Fact]
    public void A_meter_dry_down_across_the_stretch_is_left_out()
    {
        var plant = new Plant { Nickname = "Monstera", NotLogged = [new(Ago(20), Ago(5))] };
        List<CareLog> logs =
        [
            .. Waterings(plant, 40, 30, 20, 2),
            new() { PlantId = plant.Id, Kind = CareKind.MoistureReading, Moisture = 3, OccurredOn = Ago(35) },
            new() { PlantId = plant.Id, Kind = CareKind.MoistureReading, Moisture = 3, OccurredOn = Ago(25) },
            // Ten days to dry, but the stretch wasn't logged, so a watering may be missing before it
            new() { PlantId = plant.Id, Kind = CareKind.MoistureReading, Moisture = 2, OccurredOn = Ago(10) },
        ];

        var guess = Guess(plant, logs);

        Assert.Equal(WateringMode.Meter, guess.Mode);
        Assert.Equal(2, guess.LearnedFrom);
        Assert.Equal(5, guess.UsualDays);
    }

    [Fact]
    public void I_lost_track_is_not_offered_again_until_a_new_long_gap_after_the_stretch()
    {
        var plant = new Plant { Nickname = "Monstera" };
        var logs = Waterings(plant, 55, 48, 41, 34);
        Assert.True(LostTrack.Offered(plant, logs, [], Today));

        plant.NotLogged = [new(Ago(34), Today)];
        Assert.False(LostTrack.Offered(plant, logs, [], Today));

        // Logged again after it, then forgotten a second time
        var later = Today.AddDays(40);
        logs.Add(new CareLog { PlantId = plant.Id, Kind = CareKind.Watered, OccurredOn = Today.AddDays(1) });
        Assert.True(LostTrack.Offered(plant, logs, [], later));
    }

    [Fact]
    public async Task Without_a_day_each_plant_starts_from_its_own_last_watering()
    {
        var (service, plants) = Service();
        var ficus = new Plant { Nickname = "Ficus" };
        var aloe = new Plant { Nickname = "Aloe" };
        var bare = new Plant { Nickname = "Never watered" };
        foreach (var p in new[] { ficus, aloe, bare })
            await plants.SaveAsync(p);
        var logs = Waterings(ficus, 40, 33).Concat(Waterings(aloe, 60, 25)).ToList();

        Assert.Equal(2, await service.NotLoggedAsync([ficus, aloe, bare], logs, null));

        Assert.Equal([new NotLoggedStretch(Ago(33), Today)], plants.Plants[ficus.Id].NotLogged);
        Assert.Equal([new NotLoggedStretch(Ago(25), Today)], plants.Plants[aloe.Id].NotLogged);
        Assert.Empty(plants.Plants[bare.Id].NotLogged);
    }

    [Fact]
    public async Task With_a_day_every_plant_gets_the_same_stretch_once_and_older_waterings_stay()
    {
        var (service, plants) = Service();
        var ficus = new Plant { Nickname = "Ficus" };
        await plants.SaveAsync(ficus);
        var logs = Waterings(ficus, 50, 43);

        Assert.Equal(1, await service.NotLoggedAsync([ficus], [], Ago(30)));
        Assert.Equal(0, await service.NotLoggedAsync([ficus], [], Ago(30)));

        Assert.Equal([new NotLoggedStretch(Ago(30), Today)], plants.Plants[ficus.Id].NotLogged);
        Assert.Null(plants.Plants[ficus.Id].WateringSince);
        Assert.Equal(2, WateringGuess.Waterings(ficus, logs).Count);
    }

    [Fact]
    public async Task A_day_after_today_is_refused_and_today_changes_nothing()
    {
        var (service, plants) = Service();
        var ficus = new Plant { Nickname = "Ficus" };
        await plants.SaveAsync(ficus);

        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(() => service.NotLoggedAsync([ficus], [], Today.AddDays(1)));
        Assert.Equal(0, await service.NotLoggedAsync([ficus], [], Today));
        Assert.Empty(ficus.NotLogged);
    }

    [Fact]
    public async Task A_stretch_can_be_changed_and_removed()
    {
        var (service, plants) = Service();
        var first = new NotLoggedStretch(Ago(30), Today);
        var ficus = new Plant { Nickname = "Ficus", NotLogged = [first] };
        await plants.SaveAsync(ficus);

        await service.ChangeNotLoggedAsync(ficus, first, Ago(20), Ago(2));
        var changed = Assert.Single(plants.Plants[ficus.Id].NotLogged);
        Assert.Equal(new NotLoggedStretch(Ago(20), Ago(2)), changed);

        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(() => service.ChangeNotLoggedAsync(ficus, changed, Ago(2), Ago(20)));
        await Assert.ThrowsAsync<ArgumentOutOfRangeException>(() => service.ChangeNotLoggedAsync(ficus, changed, Ago(2), Today.AddDays(1)));

        await service.RemoveNotLoggedAsync(ficus, changed);
        Assert.Empty(plants.Plants[ficus.Id].NotLogged);
    }

    [Fact]
    public void A_plant_stored_before_reads_as_having_none_and_a_stretch_round_trips()
    {
        var old = JsonSerializer.Deserialize<Plant>("{\"Nickname\":\"Old\"}")!;
        Assert.Empty(old.NotLogged);

        var plant = new Plant { Nickname = "Ficus", NotLogged = [new(Ago(30), Today)] };
        var back = JsonSerializer.Deserialize<Plant>(JsonSerializer.Serialize(plant))!;
        Assert.Equal(plant.NotLogged, back.NotLogged);

        var copy = plant.Copy();
        copy.NotLogged.Clear();
        Assert.Single(plant.NotLogged);
    }
}
