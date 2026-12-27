using System.Text.Json;
using Stikling.Core.Crosses;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests;

public class KeepOrPassTests
{
    private static readonly DateTimeOffset Now = new(2026, 11, 20, 12, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 11, 20);

    private readonly FakePlantRepository plants = new();
    private readonly FakePropagationRepository propagations = new();
    private readonly FakeTimelineRepository timeline = new();

    private static string Label(Enum value) => value.ToString();

    private PlantService PlantService() => new(plants, timeline, new FixedTime(Now));

    private PropagationService PropagationService() =>
        new(propagations, plants, timeline, new FakePropagationCareLogRepository(), new FakeCareLogRepository(), new FakePhotoRepository(), new FixedTime(Now));

    private string[] Texts() => [.. timeline.Entries.OrderBy(e => e.OccurredAt).Select(e => e.Text!)];

    [Fact]
    public async Task A_verdict_on_a_plant_goes_on_its_history_and_a_change_of_mind_adds_a_line()
    {
        var plant = new Plant { Nickname = "Seedling" };
        plants.Plants[plant.Id] = plant;

        await PlantService().SetVerdictAsync(plant, KeepVerdict.Keep, "dark new leaves", null, Label);
        await PlantService().SetVerdictAsync(plant, KeepVerdict.Pass, "dark new leaves", null, Label);

        Assert.Equal((KeepVerdict.Pass, "dark new leaves"), (plant.Verdict, plant.VerdictReason));
        Assert.Equal(["Kept: dark new leaves", "Passed: dark new leaves"], Texts());
    }

    [Fact]
    public async Task A_rating_alone_is_written_and_unchanged_values_write_nothing()
    {
        var plant = new Plant { Nickname = "Seedling" };
        plants.Plants[plant.Id] = plant;
        await PlantService().SetVerdictAsync(plant, KeepVerdict.Keep, "slow", null, Label);

        await PlantService().SetVerdictAsync(plant, KeepVerdict.Keep, "slow", 4, Label);
        await PlantService().SetVerdictAsync(plant, KeepVerdict.Keep, " slow ", 4, Label);

        Assert.Equal(["Kept: slow", "Rated 4 of 5"], Texts());
    }

    [Fact]
    public async Task Clearing_the_verdict_clears_the_reason_and_rating_too()
    {
        var plant = new Plant { Nickname = "Seedling" };
        plants.Plants[plant.Id] = plant;
        await PlantService().SetVerdictAsync(plant, KeepVerdict.Keep, "slow", 3, Label);

        await PlantService().SetVerdictAsync(plant, null, "ignored", 5, Label);

        Assert.Equal((null, null, null), (plant.Verdict, plant.VerdictReason, plant.VerdictRating));
        Assert.Equal("Keep or pass cleared", Texts().Last());
    }

    [Fact]
    public async Task A_rating_out_of_range_and_a_blank_reason_are_stored_as_nothing()
    {
        var plant = new Plant { Nickname = "Seedling" };
        plants.Plants[plant.Id] = plant;

        await PlantService().SetVerdictAsync(plant, KeepVerdict.Undecided, "   ", 7, Label);

        Assert.Equal((KeepVerdict.Undecided, null, null), (plant.Verdict, plant.VerdictReason, plant.VerdictRating));
        Assert.Equal(["Undecided"], Texts());
    }

    [Fact]
    public async Task A_long_reason_is_cut_to_200_characters()
    {
        var plant = new Plant { Nickname = "Seedling" };
        plants.Plants[plant.Id] = plant;

        await PlantService().SetVerdictAsync(plant, KeepVerdict.Keep, new string('a', 300), null, Label);

        Assert.Equal(200, plant.VerdictReason!.Length);
    }

    [Fact]
    public async Task A_verdict_on_a_propagation_works_the_same_way()
    {
        var cutting = new Propagation { Nickname = "Cutting", StartedOn = Today.AddDays(-10), InitialCount = 3 };
        propagations.Propagations[cutting.Id] = cutting;
        var service = PropagationService();

        await service.SetVerdictAsync(cutting, KeepVerdict.Keep, "good roots", 4, Label);
        await service.SetVerdictAsync(cutting, KeepVerdict.Keep, "good roots", 4, Label);
        await service.SetVerdictAsync(cutting, KeepVerdict.Pass, null, 9, Label);
        await service.SetVerdictAsync(cutting, null, null, null, Label);

        Assert.Null(cutting.Verdict);
        Assert.Null(cutting.VerdictRating);
        Assert.Equal(["Kept: good roots\nRated 4 of 5", "Passed", "Keep or pass cleared"], Texts());
    }

    [Fact]
    public async Task Potting_up_gives_the_new_plants_the_verdict()
    {
        var cuttings = new Propagation
        {
            Nickname = "Cuttings",
            Genus = "Hoya",
            StartedOn = Today.AddDays(-30),
            InitialCount = 2,
            Verdict = KeepVerdict.Keep,
            VerdictReason = "dark new leaves",
            VerdictRating = 5
        };
        propagations.Propagations[cuttings.Id] = cuttings;

        var made = await PropagationService().PotUpAsync(cuttings, new PotUpRequest(2, Today));

        Assert.All(made, p => Assert.Equal((KeepVerdict.Keep, "dark new leaves", 5), (p.Verdict, p.VerdictReason, p.VerdictRating)));
    }

    [Fact]
    public async Task A_split_off_keeps_the_verdict_of_what_it_came_from()
    {
        var cuttings = new Propagation
        {
            Nickname = "Cuttings",
            StartedOn = Today.AddDays(-30),
            InitialCount = 4,
            Verdict = KeepVerdict.Pass,
            VerdictReason = "weak"
        };
        propagations.Propagations[cuttings.Id] = cuttings;

        var split = await PropagationService().SplitOffAsync(cuttings, 2, PropagationStage.Started, Today);

        Assert.Equal((KeepVerdict.Pass, "weak", null), (split.Verdict, split.VerdictReason, split.VerdictRating));
    }

    [Fact]
    public void A_plant_shows_keep_or_pass_when_raised_from_seed_or_a_cutting_or_already_has_one()
    {
        Assert.False(Verdicts.ShowsFor(new Plant()));
        Assert.True(Verdicts.ShowsFor(new Plant { RaisedAs = RaisedAs.Seed }));
        Assert.True(Verdicts.ShowsFor(new Plant { RaisedAs = RaisedAs.Cutting }));
        Assert.True(Verdicts.ShowsFor(new Plant { FromPropagationId = Guid.NewGuid() }));
        Assert.True(Verdicts.ShowsFor(new Plant { Verdict = KeepVerdict.Undecided }));
    }

    [Fact]
    public void The_summary_joins_the_parts()
    {
        Assert.Equal("Kept · 4 of 5 · dark new leaves", Verdicts.Summary(KeepVerdict.Keep, "dark new leaves", 4));
        Assert.Equal("Passed", Verdicts.Summary(KeepVerdict.Pass, null, null));
        Assert.Equal("Undecided · slow", Verdicts.Summary(KeepVerdict.Undecided, "slow", null));
        Assert.Null(Verdicts.Summary(null, "slow", 3));
    }

    [Fact]
    public void An_unknown_verdict_from_a_newer_version_reads_as_none()
    {
        var options = new JsonSerializerOptions(JsonSerializerDefaults.Web);

        var plant = JsonSerializer.Deserialize<Plant>("""{"nickname":"A","verdict":"SomethingNew"}""", options)!;
        var propagation = JsonSerializer.Deserialize<Propagation>("""{"nickname":"A","verdict":"SomethingNew"}""", options)!;

        Assert.Null(plant.Verdict);
        Assert.Null(propagation.Verdict);
    }

    // Crosses

    private static Plant Hoya(string nickname) => new() { Nickname = nickname, Genus = "Hoya" };

    private static (Cross Cross, SeedLot Lot, Plant Mum, Plant Dad) Setup()
    {
        var mum = Hoya("Mum");
        var dad = Hoya("Dad");
        var cross = new Cross
        {
            PodParentPlantId = mum.Id,
            PodParentName = "Mum",
            PollenParentPlantId = dad.Id,
            PollenParentName = "Dad",
            PollinatedOn = new DateOnly(2026, 6, 1)
        };
        return (cross, new SeedLot { CrossId = cross.Id }, mum, dad);
    }

    private static Propagation Sowing(SeedLot lot, KeepVerdict? verdict, int count = 10, int came = 6, int pottedUp = 0) => new()
    {
        Type = PropagationType.Seed,
        SeedLotId = lot.Id,
        StartedOn = new DateOnly(2026, 9, 1),
        InitialCount = count,
        SeedsGerminated = came,
        PottedUpCount = pottedUp,
        Verdict = verdict
    };

    [Fact]
    public void An_active_sowing_marked_keep_counts_its_growing_seedlings()
    {
        var (cross, lot, mum, dad) = Setup();
        var sown = Sowing(lot, KeepVerdict.Keep);
        var passed = Sowing(lot, KeepVerdict.Pass, count: 4, came: 3);

        var seedlings = new CrossBook([cross], [lot], [sown, passed], [mum, dad]).SeedlingsOf(cross);

        Assert.Equal(6, seedlings.Kept);
        Assert.Equal(3, seedlings.Passed);
    }

    [Fact]
    public void A_plant_potted_up_from_a_kept_sowing_counts_once_and_a_kept_plant_that_died_still_counts()
    {
        var (cross, lot, mum, dad) = Setup();
        var sown = Sowing(lot, KeepVerdict.Keep, pottedUp: 2);
        var alive = new Plant { Nickname = "A", FromPropagationId = sown.Id, Verdict = KeepVerdict.Keep };
        var dead = new Plant { Nickname = "B", FromPropagationId = sown.Id, Verdict = KeepVerdict.Keep, Status = PlantStatus.Died };
        var passed = new Plant { Nickname = "C", FromPropagationId = sown.Id, Verdict = KeepVerdict.Pass };
        var undecided = new Plant { Nickname = "D", FromPropagationId = sown.Id, Verdict = KeepVerdict.Undecided };

        var seedlings = new CrossBook([cross], [lot], [sown], [mum, dad, alive, dead, passed, undecided]).SeedlingsOf(cross);

        // 6 came up and 2 were potted up: 4 are still growing in the sowing, which is kept
        Assert.Equal(2 + 4, seedlings.Kept);
        Assert.Equal(1, seedlings.Passed);
    }

    [Fact]
    public void A_finished_propagation_is_not_counted_itself()
    {
        var (cross, lot, mum, dad) = Setup();
        var sown = Sowing(lot, KeepVerdict.Keep, count: 2, came: 2, pottedUp: 2);
        sown.Stage = PropagationStage.Done;
        var plant = new Plant { Nickname = "A", FromPropagationId = sown.Id, Verdict = KeepVerdict.Keep };

        var seedlings = new CrossBook([cross], [lot], [sown], [mum, dad, plant]).SeedlingsOf(cross);

        Assert.False(sown.IsActive);
        Assert.Equal(1, seedlings.Kept);
    }

    [Fact]
    public void A_pair_adds_up_what_was_kept_and_passed_over_its_crosses()
    {
        var (cross, lot, mum, dad) = Setup();
        var again = new Cross
        {
            PodParentPlantId = dad.Id,
            PodParentName = "Dad",
            PollenParentPlantId = mum.Id,
            PollenParentName = "Mum",
            PollinatedOn = new DateOnly(2026, 7, 1)
        };
        var lot2 = new SeedLot { CrossId = again.Id };
        var first = Sowing(lot, KeepVerdict.Keep);
        var second = Sowing(lot2, KeepVerdict.Pass, count: 4, came: 3);

        var pair = new CrossBook([cross, again], [lot, lot2], [first, second], [mum, dad]).PairOf(cross);

        Assert.Equal((6, 3), (pair.Kept, pair.Passed));
    }
}
