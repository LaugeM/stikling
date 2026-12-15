using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.AspNetCore.Components.Web;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Web.Components;
using PlantPage = Stikling.Web.Pages.PlantDetail;

namespace Stikling.Web.Tests;

/// <summary>
/// Checking the name of a plant whose name is unsure: the line under its name, the form that adds a
/// check, the list of every check, and the link that follows a logged flowering.
/// </summary>
public class NameCheckPanelTests : PlantPageTestSupport
{
    // The tile services register the system clock after the test's fixed one, so the fixed day is put
    // back here: the form's default day and the refusal of a day that hasn't come both read it
    public NameCheckPanelTests() => Services.AddSingleton(Clock);

    private IRenderedComponent<NameCheckPanel> Panel(Guid plantId, bool canEdit = true)
    {
        var panel = Render<NameCheckPanel>(parameters =>
        {
            parameters.Add(component => component.PlantId, plantId);
            parameters.Add(component => component.CanEdit, canEdit);
        });
        // Waited for, so a panel that draws nothing has still read the checks before the test looks
        panel.WaitForAssertion(() => Assert.True(NameCheckStore.Reads > 0));
        return panel;
    }

    private async Task<Photo> AddPhotoAsync(Guid subjectId, bool isReference = false, SubjectType subjectType = SubjectType.Plant)
    {
        var photo = new Photo
        {
            SubjectType = subjectType,
            SubjectId = subjectId,
            TakenAt = new DateTimeOffset(2026, 6, 1, 10, 0, 0, TimeSpan.Zero),
            IsReference = isReference
        };
        await PhotoStore.AddAsync(photo);
        return photo;
    }

    private static void OpenForm(IRenderedComponent<NameCheckPanel> panel)
    {
        panel.Find(".name-check-open").Click();
        panel.WaitForElement("form.name-check-form");
    }

    private static void Save(IRenderedComponent<NameCheckPanel> panel) =>
        panel.Find("form.name-check-form").Submit();

    [Fact]
    public async Task An_unsure_name_offers_a_check_and_has_nothing_to_list_yet()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Sp);

        var panel = Panel(plant.Id);

        Assert.Contains("Not checked yet", panel.Find(".name-check-latest").TextContent);
        Assert.Single(panel.FindAll(".name-check-open"));
        Assert.Empty(panel.FindAll(".name-check-history"));
        Assert.Empty(panel.FindAll("form.name-check-form"));
    }

    [Theory]
    [InlineData(null)]
    [InlineData(NameQualifier.Unknown)]
    public async Task A_sure_name_and_a_lost_one_show_no_panel(NameQualifier? qualifier)
    {
        var plant = await AddPlantAsync("Monstera", qualifier);

        var panel = Panel(plant.Id);

        Assert.Empty(panel.FindAll("#name-check"));
    }

    [Fact]
    public async Task Opening_the_form_asks_for_the_day_and_the_way_it_was_checked()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var panel = Panel(plant.Id);

        OpenForm(panel);

        // The day starts at today and can't be later
        Assert.Equal(Today.ToString("yyyy-MM-dd"), panel.Find("#name-check-on").GetAttribute("value"));
        Assert.Equal(Today.ToString("yyyy-MM-dd"), panel.Find("#name-check-on").GetAttribute("max"));
        Assert.Equal(
            ["The seller's tag", "A society's list", "A key", "Someone who knows", "Other"],
            panel.FindAll("#name-check-how option").Select(option => option.TextContent.Trim()));
    }

    [Fact]
    public async Task Saving_a_check_keeps_the_day_and_the_way_and_leaves_the_name_alone()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var panel = Panel(plant.Id);
        OpenForm(panel);

        panel.Find("#name-check-on").Change("2026-05-04");
        panel.Find("#name-check-how").Change(NameCheckHow.Key);
        Save(panel);

        panel.WaitForAssertion(() => Assert.Single(NameCheckStore.Checks));
        var saved = Assert.Single(NameCheckStore.Checks.Values);
        Assert.Equal(plant.Id, saved.PlantId);
        Assert.Equal(new DateOnly(2026, 5, 4), saved.CheckedOn);
        Assert.Equal(NameCheckHow.Key, saved.How);
        Assert.Null(saved.PhotoId);
        // The latest check shows, the form closes, and the plant keeps its unsure name
        Assert.Contains("Last checked 4 May 2026 · A key", panel.Find(".name-check-latest").TextContent);
        Assert.Empty(panel.FindAll("form.name-check-form"));
        Assert.Equal(NameQualifier.Cf, PlantStore.Plants[plant.Id].NameQualifier);
    }

    [Fact]
    public async Task A_second_check_is_another_record_and_the_list_reads_newest_first()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Aff);
        var panel = Panel(plant.Id);

        OpenForm(panel);
        panel.Find("#name-check-on").Change("2026-04-01");
        panel.Find("#name-check-how").Change(NameCheckHow.SocietyList);
        Save(panel);
        panel.WaitForAssertion(() => Assert.Empty(panel.FindAll("form.name-check-form")));

        OpenForm(panel);
        panel.Find("#name-check-on").Change("2026-06-01");
        panel.Find("#name-check-how").Change(NameCheckHow.Person);
        Save(panel);

        panel.WaitForAssertion(() => Assert.Equal(2, panel.FindAll(".name-check-row").Count));
        Assert.Equal(2, NameCheckStore.Checks.Count);
        var rows = panel.FindAll(".name-check-row");
        Assert.Contains("1 Jun 2026 · Someone who knows", rows[0].TextContent);
        Assert.Contains("1 Apr 2026 · A society's list", rows[1].TextContent);
        Assert.Equal("All checks (2)", panel.Find(".name-check-history > summary").TextContent.Trim());
        Assert.Contains("Last checked 1 Jun 2026", panel.Find(".name-check-latest").TextContent);
    }

    [Fact]
    public async Task A_photo_of_the_plant_is_kept_as_the_evidence_and_shows_in_the_list()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Sp);
        var photo = await AddPhotoAsync(plant.Id);
        var panel = Panel(plant.Id);
        OpenForm(panel);

        panel.Find(".name-check-photos .photo-pick").Click();
        Save(panel);

        panel.WaitForAssertion(() => Assert.Single(NameCheckStore.Checks));
        Assert.Equal(photo.Id, Assert.Single(NameCheckStore.Checks.Values).PhotoId);
        panel.WaitForAssertion(() => Assert.Single(panel.FindAll(".name-check-row .name-check-thumb")));
    }

    [Fact]
    public async Task A_check_can_be_saved_without_a_photo()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Sp);
        await AddPhotoAsync(plant.Id);
        var panel = Panel(plant.Id);
        OpenForm(panel);

        // No photo is the choice the form starts on, so saving straight away keeps none
        Assert.Contains("picked", panel.Find(".chip-row .chip").ClassList);
        Save(panel);

        panel.WaitForAssertion(() => Assert.Single(NameCheckStore.Checks));
        var saved = Assert.Single(NameCheckStore.Checks.Values);
        Assert.Null(saved.PhotoId);
        Assert.Empty(panel.FindAll(".name-check-row .name-check-thumb"));
    }

    [Fact]
    public async Task A_reference_photo_and_another_plants_photo_are_not_offered_as_evidence()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var other = await AddPlantAsync("Deliciosa", NameQualifier.Cf);
        await AddPhotoAsync(plant.Id);
        await AddPhotoAsync(plant.Id, isReference: true);
        await AddPhotoAsync(plant.Id, subjectType: SubjectType.Propagation);
        await AddPhotoAsync(other.Id);
        var panel = Panel(plant.Id);

        OpenForm(panel);

        Assert.Single(panel.FindAll(".name-check-photos .photo-pick"));
    }

    [Fact]
    public async Task A_way_this_version_doesnt_know_reads_as_other()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        await NameCheckStore.SaveAsync(new NameCheck
        {
            PlantId = plant.Id,
            CheckedOn = new DateOnly(2026, 3, 3),
            How = "a herbarium sheet"
        });

        var panel = Panel(plant.Id);

        Assert.Contains("Last checked 3 Mar 2026 · Other", panel.Find(".name-check-latest").TextContent);
        // The text a later version wrote is kept on the record
        Assert.Equal("a herbarium sheet", Assert.Single(NameCheckStore.Checks.Values).How);
    }

    [Fact]
    public async Task The_checks_stay_readable_after_the_name_becomes_sure_but_no_new_check_is_offered()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        await NameCheckStore.SaveAsync(new NameCheck
        {
            PlantId = plant.Id,
            CheckedOn = new DateOnly(2026, 2, 2),
            How = NameCheckHow.SellerTag
        });
        plant.NameQualifier = null;
        await PlantStore.SaveAsync(plant);

        var panel = Panel(plant.Id);

        Assert.Contains("Last checked 2 Feb 2026 · The seller's tag", panel.Find(".name-check-latest").TextContent);
        Assert.Single(panel.FindAll(".name-check-row"));
        Assert.Empty(panel.FindAll(".name-check-open"));
        Assert.Empty(panel.FindAll("form.name-check-form"));
    }

    [Fact]
    public async Task Clearing_the_day_does_not_save_a_check_for_today()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var panel = Panel(plant.Id);
        OpenForm(panel);
        panel.Find("#name-check-on").Change("");
        Save(panel);

        Assert.Contains("Pick the day", panel.Find("#name-check-errors").TextContent);
        Assert.Empty(NameCheckStore.Checks);
    }

    [Fact]
    public async Task A_day_that_has_not_come_is_refused_and_nothing_is_saved()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var panel = Panel(plant.Id);
        OpenForm(panel);

        panel.Find("#name-check-on").Change(Today.AddDays(2).ToString("yyyy-MM-dd"));
        Save(panel);

        Assert.Contains("That day hasn't come yet.", panel.Find("#name-check-errors").TextContent);
        Assert.Empty(NameCheckStore.Checks);
        // The form stays open with what was typed, so it can be put right
        Assert.Equal(Today.AddDays(2).ToString("yyyy-MM-dd"), panel.Find("#name-check-on").GetAttribute("value"));
    }

    [Fact]
    public async Task Cancel_saves_nothing()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var panel = Panel(plant.Id);
        OpenForm(panel);
        panel.Find("#name-check-how").Change(NameCheckHow.Person);

        panel.Find("form.name-check-form .form-actions .btn-link").Click();

        Assert.Empty(panel.FindAll("form.name-check-form"));
        Assert.Empty(NameCheckStore.Checks);
        Assert.Contains("Not checked yet", panel.Find(".name-check-latest").TextContent);
    }

    [Fact]
    public async Task A_save_that_fails_says_so_without_the_message_from_storage()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var panel = Panel(plant.Id);
        OpenForm(panel);

        NameCheckStore.FailNextWith = "Storage is full";
        Save(panel);

        panel.WaitForAssertion(() => Assert.Contains("The check could not be saved.", panel.Find("#name-check-errors").TextContent));
        Assert.DoesNotContain("Storage is full", panel.Find("#name-check-errors").TextContent);
        Assert.Empty(NameCheckStore.Checks);
        // Still open, with the day kept, so it can be tried again
        Assert.Single(panel.FindAll("form.name-check-form"));
    }

    [Fact]
    public async Task A_photo_that_went_meanwhile_is_left_off_and_the_check_is_saved_without_it()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var photo = await AddPhotoAsync(plant.Id);
        var panel = Panel(plant.Id);
        OpenForm(panel);
        panel.Find(".name-check-photos .photo-pick").Click();
        await PhotoStore.DeleteAsync(photo.Id);

        Save(panel);

        panel.WaitForAssertion(() => Assert.Single(NameCheckStore.Checks));
        Assert.Null(Assert.Single(NameCheckStore.Checks.Values).PhotoId);
        panel.WaitForAssertion(() => Assert.Contains("That photo is no longer here",
            panel.Find(".name-check-message").TextContent));
    }

    [Fact]
    public async Task A_photo_added_after_the_page_opened_can_be_picked_as_evidence()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var panel = Panel(plant.Id);
        var photo = await AddPhotoAsync(plant.Id);

        OpenForm(panel);

        panel.WaitForAssertion(() => Assert.Single(panel.FindAll(".name-check-photos .photo-pick")));
        panel.Find(".name-check-photos .photo-pick").Click();
        Save(panel);

        panel.WaitForAssertion(() => Assert.Single(NameCheckStore.Checks));
        Assert.Equal(photo.Id, Assert.Single(NameCheckStore.Checks.Values).PhotoId);
    }

    [Fact]
    public async Task A_photo_added_on_the_plant_page_shows_in_the_form_without_reopening_it()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var panel = Panel(plant.Id);
        OpenForm(panel);
        Assert.Empty(panel.FindAll(".name-check-photos .photo-pick"));

        await AddPhotoAsync(plant.Id);
        await panel.InvokeAsync(() => panel.Instance.ReloadAsync());

        panel.WaitForAssertion(() => Assert.Single(panel.FindAll(".name-check-photos .photo-pick")));
        Assert.Single(panel.FindAll("form.name-check-form"));
    }

    [Fact]
    public async Task A_check_whose_photo_is_gone_says_so_in_the_list()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var photo = await AddPhotoAsync(plant.Id);
        await NameCheckStore.SaveAsync(new NameCheck
        {
            PlantId = plant.Id,
            CheckedOn = Today,
            How = NameCheckHow.Key,
            PhotoId = photo.Id
        });
        await PhotoStore.DeleteAsync(photo.Id);

        var panel = Panel(plant.Id);

        Assert.Contains("The photo is no longer here", panel.Find(".name-check-row").TextContent);
        Assert.Empty(panel.FindAll(".name-check-thumb"));
    }

    [Fact]
    public async Task Going_to_another_plant_closes_the_form_and_drops_what_was_typed()
    {
        var first = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var second = await AddPlantAsync("Deliciosa", NameQualifier.Sp);
        var panel = Panel(first.Id);
        OpenForm(panel);
        panel.Find("#name-check-how").Change(NameCheckHow.Person);

        panel.Render(parameters => parameters.Add(component => component.PlantId, second.Id));

        panel.WaitForAssertion(() => Assert.Contains("Not checked yet", panel.Find(".name-check-latest").TextContent));
        Assert.Empty(panel.FindAll("form.name-check-form"));
        Assert.Empty(NameCheckStore.Checks);
    }

    [Fact]
    public async Task Someone_who_can_only_read_sees_the_checks_but_cannot_add_one()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        await NameCheckStore.SaveAsync(new NameCheck
        {
            PlantId = plant.Id,
            CheckedOn = new DateOnly(2026, 1, 5),
            How = NameCheckHow.Person
        });

        var panel = Panel(plant.Id, canEdit: false);

        Assert.Contains("Last checked 5 Jan 2026 · Someone who knows", panel.Find(".name-check-latest").TextContent);
        Assert.Single(panel.FindAll(".name-check-row"));
        Assert.Empty(panel.FindAll(".name-check-open"));
        Assert.Empty(panel.FindAll("form.name-check-form"));
    }

    [Fact]
    public async Task Logging_a_flowering_on_an_unsure_plant_offers_the_check_that_opens_the_form()
    {
        var plant = await AddPlantAsync("Monstera", NameQualifier.Cf);
        var page = PlantPage(plant.Id);

        await MarkFloweringAsync(page);

        var link = page.Find(".name-check-from-flowering");
        Assert.Equal("Check the name", link.TextContent.Trim());
        link.Click();

        // The sheet closes and the check form opens under the name
        page.WaitForAssertion(() => Assert.Single(page.FindAll("form.name-check-form")));
        Assert.Empty(page.FindAll(".name-check-from-flowering"));
        Assert.Equal(Today.ToString("yyyy-MM-dd"), page.Find("#name-check-on").GetAttribute("value"));
    }

    [Fact]
    public async Task A_sure_plant_is_offered_no_check_after_a_flowering()
    {
        var plant = await AddPlantAsync("Monstera");
        var page = PlantPage(plant.Id);

        await MarkFloweringAsync(page);

        Assert.Empty(page.FindAll(".name-check-from-flowering"));
        Assert.Empty(page.FindAll("#name-check"));
    }

    /// <summary>Opens the plant's menu, its flower-and-leaf list, and marks the flowering as in flower.</summary>
    private static async Task MarkFloweringAsync(IRenderedComponent<PlantPage> page)
    {
        await page.Find(".dock-more").ClickAsync(new MouseEventArgs());
        // The fourth row of the menu is Flower, new leaf, rest; its first row is Flowering
        await page.FindAll(".sheet-actions > li")[3].QuerySelector("button")!.ClickAsync(new MouseEventArgs());
        await page.FindAll(".sheet-actions > li")[1].QuerySelector("button")!.ClickAsync(new MouseEventArgs());

        var sheet = page.FindAll("dialog.sheet").Single(dialog => dialog.QuerySelector("#flowering-on") is not null);
        await sheet.QuerySelector(".form-actions button.btn-primary")!.ClickAsync(new MouseEventArgs());
        // The form gives way to what was saved, so the flowering is logged before the test looks on
        page.WaitForAssertion(() => Assert.Empty(page.FindAll("#flowering-on")));
    }
}
