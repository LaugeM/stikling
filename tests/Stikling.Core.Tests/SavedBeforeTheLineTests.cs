using System.Text.Json;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;

namespace Stikling.Core.Tests;

/// <summary>The record is saved before its line on the history, so a save that fails leaves no line, and a second try no second one.</summary>
public class SavedBeforeTheLineTests
{
    private static readonly DateTimeOffset Now = new(2026, 11, 6, 12, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 11, 6);

    private readonly FakePlantRepository plants = new();
    private readonly FakeTimelineRepository timeline = new();
    private readonly FixedTime time = new(Now);

    private static T Copy<T>(T record) => JsonSerializer.Deserialize<T>(JsonSerializer.Serialize(record))!;

    private static string Label(Enum value) => value.ToString();

    private static InvalidOperationException Full => new("The device is full");

    private async Task<(ProblemService Service, FakeProblemRepository Problems, Problem Problem)> ProblemAsync()
    {
        var problems = new FakeProblemRepository();
        var service = new ProblemService(problems, new FakeProblemUpdateRepository(), timeline, time);
        var problem = await service.OpenAsync(new Plant { Nickname = "Fig" },
            new Problem { StartedOn = Today, Signs = [nameof(ProblemSign.YellowLeaves)] }, []);
        timeline.Entries.Clear();
        return (service, problems, Copy(problem));
    }

    [Fact]
    public async Task A_problem_that_could_not_be_closed_or_reopened_gets_no_line_and_the_next_try_writes_one()
    {
        var (service, problems, problem) = await ProblemAsync();

        problems.FailNextSave = Full;
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.CloseAsync(problem, ProblemOutcome.WentAway, Today));
        Assert.Empty(timeline.Entries);
        Assert.True(await service.CloseAsync(problem, ProblemOutcome.WentAway, Today));
        Assert.Equal(problem.ClosedTimelineEntryId, Assert.Single(timeline.Entries).Id);

        problems.FailNextSave = Full;
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.ReopenAsync(problem));
        Assert.Single(timeline.Entries);
        await service.ReopenAsync(problem);
        Assert.Equal(2, timeline.Entries.Count);
    }

    [Fact]
    public async Task A_problem_closed_without_its_line_is_closed_and_says_so()
    {
        var (service, _, problem) = await ProblemAsync();

        timeline.FailNextSave = Full;
        await Assert.ThrowsAsync<PartlySavedException>(() => service.CloseAsync(problem, ProblemOutcome.WentAway, Today));

        Assert.Equal(ProblemOutcome.WentAway, problem.Outcome);
        Assert.False(await service.CloseAsync(problem, ProblemOutcome.Died, Today));
    }

    [Fact]
    public async Task A_plant_that_could_not_be_marked_on_a_case_gets_no_line_and_the_next_try_writes_one()
    {
        var cases = new FakePestCaseRepository();
        var plant = new Plant { Nickname = "Fig" };
        var item = new PestCase { Scope = PestScope.PickedPlants, Pest = Pest.SpiderMites, StartedOn = Today, PlantIds = [plant.Id] };
        await cases.SaveAsync(item);
        var service = new PestFoundService(cases, timeline, time);
        var shown = Copy(item);

        cases.FailNextSave = Full;
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.MarkAsync(shown, plant, Today));
        Assert.Empty(timeline.Entries);

        await service.MarkAsync(shown, plant, Today);
        Assert.Single(timeline.Entries);
    }

    private async Task<(Plant Plant, Plant First, Plant Second)> PotAsync()
    {
        var plant = new Plant { Nickname = "A", UpdatedAt = Now };
        var first = new Plant { Nickname = "B", PottedWithPlantId = plant.Id, UpdatedAt = Now };
        var second = new Plant { Nickname = "C", PottedWithPlantId = plant.Id, UpdatedAt = Now };
        foreach (var p in new[] { plant, first, second })
            await plants.SaveAsync(p);
        return (plant, first, second);
    }

    private PlantStatus Status(Plant plant) => plants.Plants[plant.Id].Status;

    [Fact]
    public async Task A_line_that_fails_does_not_keep_the_plants_in_the_same_pot_from_following()
    {
        var (plant, first, second) = await PotAsync();
        var service = new PlantService(plants, timeline, time);
        var sheet = new SheetEdit<Plant>(Copy(plant));

        timeline.FailNextSave = Full;
        await Assert.ThrowsAsync<PartlySavedException>(() => service.SetStatusAsync(sheet, p => p.Status = PlantStatus.Died, Label));

        Assert.Equal((PlantStatus.Died, PlantStatus.Died, PlantStatus.Died), (Status(plant), Status(first), Status(second)));
    }

    [Fact]
    public async Task A_second_try_finishes_the_plants_in_the_same_pot_and_writes_no_second_line()
    {
        var (plant, first, second) = await PotAsync();
        var service = new PlantService(plants, timeline, time);
        var sheet = new SheetEdit<Plant>(Copy(plant));

        // The plant itself is saved, and the first one in its pot is not
        var failing = true;
        Func<Enum, string> label = value =>
        {
            if (failing && Status(plant) == PlantStatus.Died)
                plants.FailNextSave = Full;
            return Label(value);
        };
        await Assert.ThrowsAsync<PartlySavedException>(() => service.SetStatusAsync(sheet, p => p.Status = PlantStatus.Died, label));
        failing = false;
        plants.FailNextSave = null;
        Assert.Equal(PlantStatus.Died, Status(plant));
        Assert.Equal(PlantStatus.Active, Status(second));

        Assert.True((await service.SetStatusAsync(sheet, p => p.Status = PlantStatus.Died, Label)).Saved);

        Assert.Equal((PlantStatus.Died, PlantStatus.Died), (Status(first), Status(second)));
        Assert.All(new[] { plant, first, second }, p => Assert.Single(timeline.Entries, e => e.SubjectId == p.Id));
    }

    [Fact]
    public async Task The_same_flag_put_on_twice_keeps_the_first_day_without_asking()
    {
        var plant = new Plant { Nickname = "Fig", UpdatedAt = Now };
        await plants.SaveAsync(plant);
        var sheet = new SheetEdit<Plant>(Copy(plant));
        plant.Attention = new("Brown tips", Today.AddDays(-3));
        plant.UpdatedAt = plant.UpdatedAt.AddMinutes(1);

        var outcome = await sheet.SaveAsync(p =>
        {
            p.Attention = new("Brown tips", Today);
            p.AttentionLater = null;
        }, plants.GetWithDeletedAsync, (_, p) => plants.SaveAsync(p));

        Assert.True(outcome.Saved);
        Assert.Equal(Today.AddDays(-3), sheet.Shown.Attention!.Since);
    }

    [Fact]
    public async Task The_same_flag_with_another_start_is_still_asked_about()
    {
        var plant = new Plant { Nickname = "Fig", UpdatedAt = Now };
        await plants.SaveAsync(plant);
        var sheet = new SheetEdit<Plant>(Copy(plant));
        plant.Attention = new("Brown tips", Today.AddDays(-3));
        plant.UpdatedAt = plant.UpdatedAt.AddMinutes(1);

        var outcome = await sheet.SaveAsync(p =>
        {
            p.Attention = new("Brown tips", Today);
            p.AttentionLater = new(Today, LooseDate.Of(2027, 3));
        }, plants.GetWithDeletedAsync, (_, p) => plants.SaveAsync(p));

        Assert.False(outcome.Saved);
        Assert.True(sheet.Edit.IsAsking);
    }
}
