using System.Globalization;
using System.Text.Json;
using AngleSharp.Dom;
using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Propagations;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>What is typed in a sheet on a plant's page, and its buttons, when another device changes the plant meanwhile.</summary>
public class KeepNewerPlantSheetTests : PlantPageTestSupport
{
    private IRenderedComponent<IComponent> page = null!;

    private async Task<Plant> OpenAsync()
    {
        var plant = await AddPlantAsync("Fig");
        // Only a plant that was raised here has keep or pass
        (plant.Origin, plant.RaisedAs) = (PlantOrigin.Purchased, RaisedAs.Seed);
        page = PlantPage(plant.Id);
        page.WaitForAssertion(() => page.Find(".dock-more"));
        return plant;
    }

    private Plant Stored(Guid id) => PlantStore.Plants[id];

    // A sync puts another copy in the database, so the page still has the old one
    private void ChangeElsewhere(Guid id, Action<Plant> change)
    {
        var copy = JsonSerializer.Deserialize<Plant>(JsonSerializer.Serialize(Stored(id)))!;
        change(copy);
        copy.UpdatedAt = copy.UpdatedAt.AddMinutes(1);
        PlantStore.Plants[id] = copy;
    }

    private void DeleteElsewhere(Guid id) => ChangeElsewhere(id, p => p.DeletedAt = Clock.GetUtcNow());

    private void Row(string text) => page.FindAll(".sheet-action").First(r => r.QuerySelector("b")?.TextContent == text).Click();

    private IElement Save => page.Find(".sheet .form-actions .btn-primary, .sheet .form-actions .btn-danger, .sheet .attention-panel .btn-primary");

    private async Task<Plant> OpenVerdictAsync()
    {
        var plant = await OpenAsync();
        page.Find(".dock-more").Click();
        Row("Health");
        Row("Keep or pass");
        page.Find(".sheet .chip").Click();
        page.Find(".sheet textarea").Input("Typed");
        return plant;
    }

    [Fact]
    public async Task A_verdict_keeps_what_was_written_elsewhere()
    {
        var plant = await OpenVerdictAsync();
        ChangeElsewhere(plant.Id, p => p.Notes = "From the other device");

        Save.Click();

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored(plant.Id).VerdictReason));
        Assert.Equal("From the other device", Stored(plant.Id).Notes);
        Assert.Empty(page.FindAll(".newer-version"));
    }

    [Fact]
    public async Task A_verdict_given_elsewhere_too_is_asked_about()
    {
        var plant = await OpenVerdictAsync();
        ChangeElsewhere(plant.Id, p => (p.Verdict, p.VerdictReason) = (KeepVerdict.Pass, "From the other device"));

        Save.Click();

        page.WaitForAssertion(() => Assert.Contains("From the other device", page.Find(".newer-version").TextContent));
        Assert.Equal(KeepVerdict.Pass, Stored(plant.Id).Verdict);

        page.Find(".newer-version input[value=mine]").Change("mine");
        Save.Click();

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored(plant.Id).VerdictReason));
        Assert.Equal(KeepVerdict.Keep, Stored(plant.Id).Verdict);
        Assert.Single(TimelineStore.Entries, e => e.SubjectId == plant.Id);
    }

    [Fact]
    public async Task A_verdict_on_a_deleted_plant_leaves_it_deleted_until_it_is_brought_back()
    {
        var plant = await OpenVerdictAsync();
        DeleteElsewhere(plant.Id);

        Save.Click();

        page.WaitForAssertion(() => page.Find(".newer-version"));
        Assert.True(Stored(plant.Id).IsDeleted);

        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.False(Stored(plant.Id).IsDeleted));
        Assert.Equal("Typed", Stored(plant.Id).VerdictReason);
    }

    [Fact]
    public async Task A_deleted_plant_can_be_left_deleted_and_the_page_says_it_is_gone()
    {
        var plant = await OpenVerdictAsync();
        DeleteElsewhere(plant.Id);
        Save.Click();
        page.WaitForAssertion(() => page.Find(".newer-version"));

        page.Find(".newer-version .btn-link").Click();

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".dock-more")));
        Assert.True(Stored(plant.Id).IsDeleted);
    }

    [Fact]
    public async Task A_flag_put_on_elsewhere_too_is_asked_about()
    {
        var plant = await OpenAsync();
        page.Find(".dock-more").Click();
        Row("Health");
        Row("Flag it");
        page.Find(".sheet input.form-control").Input("Typed");
        ChangeElsewhere(plant.Id, p => p.Attention = Attention.Change(null, "From the other device", Today));

        page.FindAll(".sheet .btn-primary")[^1].Click();

        page.WaitForAssertion(() => Assert.Contains("From the other device", page.Find(".newer-version").TextContent));
        Assert.Equal("From the other device", Stored(plant.Id).Attention!.Reason);

        page.Find(".newer-version input[value=mine]").Change("mine");
        page.FindAll(".sheet .btn-primary")[^1].Click();

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored(plant.Id).Attention!.Reason));
    }

    private async Task<Plant> OpenGivenAwayAsync()
    {
        var plant = await OpenAsync();
        page.Find(".dock-more").Click();
        Row("It's not here any more");
        Row("Gave it away or sold it");
        page.Find("#left-to").Change("Typed");
        return plant;
    }

    [Fact]
    public async Task How_it_left_keeps_what_was_written_elsewhere()
    {
        var plant = await OpenGivenAwayAsync();
        ChangeElsewhere(plant.Id, p => p.Notes = "From the other device");

        Save.Click();

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored(plant.Id).LeftTo));
        Assert.Equal(PlantStatus.GivenAway, Stored(plant.Id).Status);
        Assert.Equal("From the other device", Stored(plant.Id).Notes);
    }

    [Fact]
    public async Task How_it_left_is_asked_about_when_it_left_another_way_elsewhere()
    {
        var plant = await OpenGivenAwayAsync();
        ChangeElsewhere(plant.Id, p => (p.Status, p.StatusSince, p.CauseOfDeath) = (PlantStatus.Died, Today, "From the other device"));

        Save.Click();

        page.WaitForAssertion(() => page.Find(".newer-version"));
        Assert.Equal(PlantStatus.Died, Stored(plant.Id).Status);
    }

    [Fact]
    public async Task The_question_shows_who_got_it_on_each_side_when_it_was_given_away_twice()
    {
        var plant = await OpenGivenAwayAsync();
        page.Find("#left-to").Change("Neighbour");
        ChangeElsewhere(plant.Id, p => (p.Status, p.StatusSince, p.LeftTo) = (PlantStatus.GivenAway, Today, "Cousin"));

        Save.Click();

        page.WaitForAssertion(() => page.Find(".newer-version"));
        var question = page.Find(".newer-version").TextContent;
        Assert.Contains("Neighbour", question);
        Assert.Contains("Cousin", question);
    }

    // The page loads again when a sync has brought something
    private void Sync() => page.InvokeAsync(Services.GetRequiredService<SyncRunner>().NotifyChanged);

    [Fact]
    public async Task What_is_typed_is_still_there_when_the_plant_is_deleted_elsewhere_and_the_page_loads_again()
    {
        var plant = await OpenVerdictAsync();
        DeleteElsewhere(plant.Id);
        Sync();

        Save.Click();
        page.WaitForAssertion(() => page.Find(".newer-version"));
        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.False(Stored(plant.Id).IsDeleted));
        Assert.Equal("Typed", Stored(plant.Id).VerdictReason);
        page.WaitForAssertion(() => page.Find(".dock-more"));
    }

    [Fact]
    public async Task How_it_left_is_still_there_when_the_plant_is_deleted_elsewhere_and_the_page_loads_again()
    {
        var plant = await OpenGivenAwayAsync();
        DeleteElsewhere(plant.Id);
        Sync();

        Save.Click();
        page.WaitForAssertion(() => page.Find(".newer-version"));
        page.Find(".newer-version .btn-link").Click();

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".dock-more")));
        Assert.True(Stored(plant.Id).IsDeleted);
    }

    [Fact]
    public async Task The_page_shows_what_was_saved_when_it_loaded_again_with_the_sheet_open()
    {
        var plant = await OpenVerdictAsync();
        ChangeElsewhere(plant.Id, p => p.Notes = "From the other device");
        Sync();

        Save.Click();

        page.WaitForAssertion(() => Assert.Contains("Typed", page.Markup));
        Assert.Equal("From the other device", Stored(plant.Id).Notes);
    }

    [Theory]
    [InlineData(PlantStatus.Sold, "Sold for", "Swapped for")]
    [InlineData(PlantStatus.GivenAway, "Swapped for", "Sold for")]
    public async Task What_it_left_for_has_the_name_it_has_on_the_form(PlantStatus elsewhere, string name, string otherName)
    {
        var plant = await OpenGivenAwayAsync();
        ChangeElsewhere(plant.Id, p => (p.Status, p.StatusSince, p.LeftTo, p.LeftFor) = (elsewhere, Today, "Cousin", "A pot"));

        Save.Click();

        page.WaitForAssertion(() => page.Find(".newer-version"));
        var newer = page.Find(".newer-version input[value=newer]").ParentElement!.TextContent;
        Assert.Contains(name, newer);
        Assert.DoesNotContain(otherName, newer);
    }

    [Fact]
    public async Task The_star_keeps_what_was_written_elsewhere()
    {
        var plant = await OpenAsync();
        ChangeElsewhere(plant.Id, p => p.Notes = "From the other device");

        page.Find("[aria-label=Favourite]").Click();

        page.WaitForAssertion(() => Assert.True(Stored(plant.Id).Favourite));
        Assert.Equal("From the other device", Stored(plant.Id).Notes);
    }

    [Fact]
    public async Task The_star_does_not_bring_a_deleted_plant_back()
    {
        var plant = await OpenAsync();
        DeleteElsewhere(plant.Id);

        page.Find("[aria-label=Favourite]").Click();

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".dock-more")));
        Assert.True(Stored(plant.Id).IsDeleted);
    }

    private void BringBack() => page.WaitForElement(".newer-version .btn-outline-primary").Click();

    private void Press(string text) => page.FindAll(".sheet button").First(b => b.TextContent.Trim() == text).Click();

    private void OpenRow(string group, string row)
    {
        page.Find(".dock-more").Click();
        Row(group);
        Row(row);
    }

    [Fact]
    public async Task What_is_typed_after_the_question_is_what_comes_back_with_the_plant()
    {
        var plant = await OpenVerdictAsync();
        DeleteElsewhere(plant.Id);
        Save.Click();
        page.WaitForElement(".newer-version");

        page.Find(".sheet textarea").Input("Typed and more");
        BringBack();

        page.WaitForAssertion(() => Assert.False(Stored(plant.Id).IsDeleted));
        Assert.Equal("Typed and more", Stored(plant.Id).VerdictReason);
    }

    [Fact]
    public async Task A_flag_typed_after_the_question_is_what_comes_back_with_the_plant()
    {
        var plant = await OpenAsync();
        OpenRow("Health", "Flag it");
        page.Find(".sheet input.form-control").Input("Typed");
        DeleteElsewhere(plant.Id);
        page.FindAll(".sheet .btn-primary")[^1].Click();
        page.WaitForElement(".newer-version");

        page.Find(".sheet input.form-control").Input("Typed and more");
        BringBack();

        page.WaitForAssertion(() => Assert.False(Stored(plant.Id).IsDeleted));
        Assert.Equal("Typed and more", Stored(plant.Id).Attention!.Reason);
    }

    [Fact]
    public async Task Clearing_the_choice_clears_it_when_that_is_the_answer_to_the_question()
    {
        var plant = await OpenAsync();
        ChangeElsewhere(plant.Id, p => (p.Verdict, p.VerdictReason) = (KeepVerdict.Keep, "A"));
        Sync();
        OpenRow("Health", "Keep or pass");
        ChangeElsewhere(plant.Id, p => (p.Verdict, p.VerdictReason) = (KeepVerdict.Pass, "From the other device"));

        Press("Clear the choice");
        page.WaitForElement(".newer-version input[value=mine]").Change("mine");
        Save.Click();

        page.WaitForAssertion(() => Assert.Null(Stored(plant.Id).Verdict));
        Assert.Null(Stored(plant.Id).VerdictReason);
    }

    [Fact]
    public async Task Taking_the_newer_keep_does_not_ask_to_mark_the_plant_as_gone()
    {
        var plant = await OpenAsync();
        OpenRow("Health", "Keep or pass");
        page.FindAll(".sheet .chip").First(c => c.TextContent.Contains("Pass", StringComparison.Ordinal)).Click();
        ChangeElsewhere(plant.Id, p => (p.Verdict, p.VerdictReason) = (KeepVerdict.Keep, "From the other device"));
        Save.Click();
        page.WaitForElement(".newer-version input[value=newer]").Change("newer");

        Save.Click();

        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".newer-version")));
        Assert.Equal(KeepVerdict.Keep, Stored(plant.Id).Verdict);
        Assert.Empty(page.FindAll(".sheet .form-actions"));
    }

    [Theory]
    [InlineData("Health", "Quarantine", "Put in quarantine")]
    [InlineData("Flower, new leaf, rest", "Dormant", "Mark as dormant")]
    public async Task A_day_set_elsewhere_is_kept_until_the_sheet_is_saved_again(string group, string row, string save)
    {
        var plant = await OpenAsync();
        OpenRow(group, row);
        // The page's own day comes from the clock of the machine
        const string mine = "2026-06-13";
        page.Find("dialog input[type=date]").Change(mine);
        var theirs = Today.AddDays(-4);
        ChangeElsewhere(plant.Id, p => _ = row == "Dormant" ? p.DormantSince = theirs : p.QuarantinedSince = theirs);
        DateOnly? Day() => row == "Dormant" ? Stored(plant.Id).DormantSince : Stored(plant.Id).QuarantinedSince;

        Press(save);
        page.WaitForAssertion(() => Assert.Contains("somewhere else", page.Find("dialog .alert-danger").TextContent));
        Assert.Equal(theirs, Day());

        Press(save);
        page.WaitForAssertion(() => Assert.Equal(DateOnly.Parse(mine, CultureInfo.InvariantCulture), Day()));
    }

    [Fact]
    public async Task Starting_a_move_that_was_started_elsewhere_says_so()
    {
        var plant = await OpenAsync();
        OpenRow("Pot", "Moving to semi-hydro");
        ChangeElsewhere(plant.Id, p => p.TransitionSince = Today.AddDays(-4));

        Press("Start tracking");

        page.WaitForAssertion(() => Assert.Contains("already started somewhere else", page.Markup));
        Assert.Equal(Today.AddDays(-4), Stored(plant.Id).TransitionSince);
    }
}

/// <summary>The same sheets on the page of a propagation.</summary>
public class KeepNewerPropagationSheetTests : PropagationPageTestSupport
{
    private IRenderedComponent<IComponent> page = null!;

    private Dictionary<Guid, Propagation> Records => ((InMemoryPropagations)PropagationStore).Records;

    private void ChangeElsewhere(Guid id, Action<Propagation> change)
    {
        var copy = JsonSerializer.Deserialize<Propagation>(JsonSerializer.Serialize(Records[id]))!;
        change(copy);
        copy.UpdatedAt = copy.UpdatedAt.AddMinutes(1);
        Records[id] = copy;
    }

    private async Task<Guid> OpenAsync(string row)
    {
        var cutting = await AddCuttingAsync("Coleus");
        page = PropagationPage(cutting.Id);
        page.WaitForAssertion(() => page.Find(".dock-more"));
        page.Find(".dock-more").Click();
        page.FindAll(".sheet-action").First(r => r.QuerySelector("b")?.TextContent == row).Click();
        return cutting.Id;
    }

    private async Task<Guid> OpenVerdictAsync()
    {
        var id = await OpenAsync("Keep or pass");
        page.Find(".sheet .chip").Click();
        page.Find(".sheet textarea").Input("Typed");
        return id;
    }

    private void Save() => page.FindAll(".sheet .btn-primary")[^1].Click();

    private void Sync() => page.InvokeAsync(Services.GetRequiredService<SyncRunner>().NotifyChanged);

    [Fact]
    public async Task What_is_typed_is_still_there_when_the_propagation_is_deleted_elsewhere_and_the_page_loads_again()
    {
        var id = await OpenVerdictAsync();
        ChangeElsewhere(id, p => p.DeletedAt = Clock.GetUtcNow());
        Sync();

        Save();
        page.WaitForAssertion(() => page.Find(".newer-version"));
        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.False(Records[id].IsDeleted));
        Assert.Equal("Typed", Records[id].VerdictReason);
    }

    [Fact]
    public async Task The_page_shows_what_was_saved_when_it_loaded_again_with_the_sheet_open()
    {
        var id = await OpenVerdictAsync();
        ChangeElsewhere(id, p => p.Notes = "From the other device");
        Sync();

        Save();

        page.WaitForAssertion(() => Assert.Contains("Typed", page.Markup));
        Assert.Equal("From the other device", Records[id].Notes);
    }

    [Fact]
    public async Task A_verdict_keeps_what_was_written_elsewhere()
    {
        var id = await OpenVerdictAsync();
        ChangeElsewhere(id, p => p.Notes = "From the other device");

        Save();

        page.WaitForAssertion(() => Assert.Equal("Typed", Records[id].VerdictReason));
        Assert.Equal("From the other device", Records[id].Notes);
        Assert.Empty(page.FindAll(".newer-version"));
    }

    [Fact]
    public async Task A_verdict_given_elsewhere_too_is_asked_about()
    {
        var id = await OpenVerdictAsync();
        ChangeElsewhere(id, p => (p.Verdict, p.VerdictReason) = (KeepVerdict.Pass, "From the other device"));

        Save();

        page.WaitForAssertion(() => Assert.Contains("From the other device", page.Find(".newer-version").TextContent));
        Assert.Equal(KeepVerdict.Pass, Records[id].Verdict);

        page.Find(".newer-version input[value=mine]").Change("mine");
        Save();

        page.WaitForAssertion(() => Assert.Equal("Typed", Records[id].VerdictReason));
    }

    [Fact]
    public async Task A_verdict_on_a_deleted_propagation_leaves_it_deleted_until_it_is_brought_back()
    {
        var id = await OpenVerdictAsync();
        ChangeElsewhere(id, p => p.DeletedAt = Clock.GetUtcNow());

        Save();

        page.WaitForAssertion(() => page.Find(".newer-version"));
        Assert.True(Records[id].IsDeleted);

        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.False(Records[id].IsDeleted));
        Assert.Equal("Typed", Records[id].VerdictReason);
    }

    [Fact]
    public async Task A_flag_put_on_elsewhere_too_is_asked_about()
    {
        var id = await OpenAsync("Flag it");
        page.Find(".sheet input.form-control").Input("Typed");
        ChangeElsewhere(id, p => p.Attention = Attention.Change(null, "From the other device", Today));

        Save();

        page.WaitForAssertion(() => Assert.Contains("From the other device", page.Find(".newer-version").TextContent));
        Assert.Equal("From the other device", Records[id].Attention!.Reason);
    }

    [Fact]
    public async Task What_is_typed_after_the_question_is_what_comes_back_with_the_propagation()
    {
        var id = await OpenVerdictAsync();
        ChangeElsewhere(id, p => p.DeletedAt = Clock.GetUtcNow());
        Save();
        page.WaitForElement(".newer-version");

        page.Find(".sheet textarea").Input("Typed and more");
        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.False(Records[id].IsDeleted));
        Assert.Equal("Typed and more", Records[id].VerdictReason);
    }

    // The page's own day comes from the clock of the machine
    private const string Mine = "2026-06-13";

    private async Task<Guid> OpenStageAsync()
    {
        var cutting = await AddCuttingAsync("Coleus");
        page = PropagationPage(cutting.Id);
        page.WaitForElement(".dock-stage").Click();
        return cutting.Id;
    }

    [Fact]
    public async Task A_stage_picked_on_a_propagation_finished_elsewhere_says_so()
    {
        var id = await OpenStageAsync();
        ChangeElsewhere(id, p => p.Stage = PropagationStage.Failed);

        page.Find("#stage-Rooting").Change("on");

        page.WaitForAssertion(() => Assert.Contains("finished somewhere else", page.Markup));
        Assert.Equal(PropagationStage.Failed, Records[id].Stage);
    }

    [Fact]
    public async Task A_first_root_seen_elsewhere_is_kept_until_the_day_is_saved_again()
    {
        var id = await OpenStageAsync();
        page.FindAll(".sheet button").First(b => b.TextContent.Trim() == "Add the date").Click();
        page.Find(".leaf-day input[type=date]").Change(Mine);
        ChangeElsewhere(id, p => p.FirstRootOn = Today.AddDays(-4));

        page.Find(".leaf-day .btn-primary").Click();
        page.WaitForAssertion(() => Assert.Contains("somewhere else", page.Find(".leaf-day [role=alert]").TextContent));
        Assert.Equal(Today.AddDays(-4), Records[id].FirstRootOn);

        page.Find(".leaf-day .btn-primary").Click();
        page.WaitForAssertion(() => Assert.Equal(DateOnly.Parse(Mine, CultureInfo.InvariantCulture), Records[id].FirstRootOn));
    }

    [Fact]
    public async Task A_dormancy_started_elsewhere_keeps_its_day()
    {
        var id = await OpenAsync("Dormant");
        ChangeElsewhere(id, p => p.DormantSince = Today.AddDays(-4));

        Save();

        page.WaitForAssertion(() => Assert.Contains("somewhere else", page.Find("dialog .alert-danger").TextContent));
        Assert.Equal(Today.AddDays(-4), Records[id].DormantSince);
    }
}
