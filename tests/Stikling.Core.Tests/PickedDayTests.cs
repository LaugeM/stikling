using System.Text.Json;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests;

/// <summary>A day picked in a sheet or a field, when the same day was set or removed on another device meanwhile.</summary>
public class PickedDayTests
{
    private static readonly DateTimeOffset Now = new(2026, 11, 6, 12, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 11, 6);
    private static readonly DateOnly Theirs = Today.AddDays(-4);
    private static readonly DateOnly Mine = Today.AddDays(-2);

    private readonly FakePlantRepository plants = new();
    private readonly FakePropagationRepository propagations = new();
    private readonly FakeTimelineRepository timeline = new();

    private static T Copy<T>(T record) => JsonSerializer.Deserialize<T>(JsonSerializer.Serialize(record))!;

    private static string Label(Enum value) => value.ToString();

    private PlantService Plants => new(plants, timeline, new FixedTime(Now));

    private PropagationService Propagations => new(propagations, plants, timeline, new FakePropagationCareLogRepository(),
        new FakeCareLogRepository(), new FakePhotoRepository(), new FixedTime(Now));

    // The page has the copy, and another device changed what is stored
    private async Task<(Plant Stored, Plant Shown)> PlantAsync(Action<Plant> elsewhere)
    {
        var stored = new Plant { Nickname = "Fig", UpdatedAt = Now };
        await plants.SaveAsync(stored);
        var shown = Copy(stored);
        elsewhere(stored);
        stored.UpdatedAt = stored.UpdatedAt.AddMinutes(1);
        return (stored, shown);
    }

    private async Task<(Propagation Stored, Propagation Shown)> CuttingAsync(Action<Propagation> elsewhere)
    {
        var stored = new Propagation { Nickname = "Coleus", StartedOn = Today.AddDays(-30), UpdatedAt = Now };
        await propagations.SaveAsync(stored);
        var shown = Copy(stored);
        elsewhere(stored);
        stored.UpdatedAt = stored.UpdatedAt.AddMinutes(1);
        return (stored, shown);
    }

    [Fact]
    public void A_day_set_elsewhere_stops_the_first_save_and_not_the_next()
    {
        var picked = new PickedDay(null);

        Assert.False(picked.MayReplace(Theirs, Mine));
        Assert.True(picked.WasChangedElsewhere);
        Assert.Equal(Theirs, picked.Stored);

        Assert.True(picked.MayReplace(Theirs, Mine));
        Assert.False(picked.WasChangedElsewhere);
    }

    [Fact]
    public void A_day_removed_elsewhere_stops_too_and_the_same_day_does_not()
    {
        Assert.False(new PickedDay(Theirs).MayReplace(null, Mine));
        Assert.True(new PickedDay(null).MayReplace(Mine, Mine));
        Assert.True(new PickedDay(Theirs).MayReplace(Theirs, Mine));
    }

    [Fact]
    public async Task A_plant_keeps_the_day_it_went_dormant_until_it_is_saved_again()
    {
        var (stored, shown) = await PlantAsync(p => p.DormantSince = Theirs);
        var picked = new PickedDay(null);

        await Plants.SetDormantAsync(shown, Mine, Label, picked);
        Assert.True(picked.WasChangedElsewhere);
        Assert.Equal((Theirs, Theirs), (stored.DormantSince!.Value, shown.DormantSince!.Value));

        await Plants.SetDormantAsync(shown, Mine, Label, picked);
        Assert.False(picked.WasChangedElsewhere);
        Assert.Equal(Mine, shown.DormantSince);
    }

    [Fact]
    public async Task A_step_of_a_move_keeps_the_day_it_got_elsewhere()
    {
        var (stored, shown) = await PlantAsync(p => (p.TransitionSince, p.RootsWashedOn) = (Today.AddDays(-10), Theirs));
        var picked = new PickedDay(null);

        await Plants.SetTransitionStepAsync(shown, TransitionStep.RootsWashed, Mine, Label, picked);

        Assert.True(picked.WasChangedElsewhere);
        Assert.Equal(Theirs, stored.RootsWashedOn);
    }

    [Fact]
    public async Task Starting_a_move_that_was_started_elsewhere_says_so()
    {
        var (stored, shown) = await PlantAsync(p => p.TransitionSince = Theirs);
        // The page read the plant again with the sheet open
        shown.TransitionSince = Theirs;

        Assert.False(await Plants.StartTransitionAsync(shown, Mine, GrowingMedium.Leca, null, Label, wasTracked: false));

        Assert.Equal(Theirs, stored.TransitionSince);
    }

    [Fact]
    public async Task A_propagation_keeps_the_days_it_got_elsewhere()
    {
        var (stored, shown) = await CuttingAsync(p => (p.FirstRootOn, p.FirstLeafOn, p.DormantSince) = (Theirs, Theirs, Theirs));

        Assert.False(await Propagations.RecordMilestoneAsync(shown, Milestone.FirstRoot, Label, Mine, new(null)));
        Assert.False(await Propagations.RecordMilestoneAsync(shown, Milestone.FirstLeaf, Label, Mine, new(null)));
        var dormant = new PickedDay(null);
        await Propagations.SetDormantAsync(shown, Mine, Label, dormant);

        Assert.True(dormant.WasChangedElsewhere);
        Assert.Equal((Theirs, Theirs, Theirs), (stored.FirstRootOn!.Value, stored.FirstLeafOn!.Value, stored.DormantSince!.Value));
        Assert.Empty(timeline.Entries);
    }

    [Fact]
    public async Task Clearing_a_first_sign_leaves_another_day_set_elsewhere()
    {
        var (stored, shown) = await CuttingAsync(p => p.FirstRootOn = Theirs);
        var picked = new PickedDay(Mine);

        Assert.False(await Propagations.SetSignAsync(shown, p => p.FirstRootOn, p => p.FirstRootOn = null, picked));
        Assert.Equal((Theirs, Theirs), (stored.FirstRootOn!.Value, shown.FirstRootOn!.Value));

        Assert.True(await Propagations.SetSignAsync(shown, p => p.FirstRootOn, p => p.FirstRootOn = null, picked));
        Assert.Null(shown.FirstRootOn);
    }

    [Fact]
    public async Task A_first_sign_on_a_deleted_propagation_still_says_it_is_gone()
    {
        var (_, shown) = await CuttingAsync(p => p.DeletedAt = Now);

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            Propagations.SetSignAsync(shown, p => p.FirstRootOn, p => p.FirstRootOn = Mine, new(null)));
    }

    [Fact]
    public async Task A_stage_says_whether_the_propagation_is_there_now()
    {
        var (_, open) = await CuttingAsync(_ => { });
        Assert.True(await Propagations.SetStageAsync(open, PropagationStage.Rooting, Label));

        var (stored, finished) = await CuttingAsync(p => p.Stage = PropagationStage.Failed);
        Assert.False(await Propagations.SetStageAsync(finished, PropagationStage.Rooting, Label));
        Assert.Equal(PropagationStage.Failed, stored.Stage);

        var (_, deleted) = await CuttingAsync(p => p.DeletedAt = Now);
        Assert.False(await Propagations.SetStageAsync(deleted, PropagationStage.Rooting, Label));
    }
}
