using Bunit;
using Stikling.Core.Models;
using PlantPage = Stikling.Web.Pages.PlantDetail;

namespace Stikling.Web.Tests;

/// <summary>
/// Only a note comes back on Today. The composer offers it once there are words, and the editor only
/// while the entry is still a note when it is saved.
/// </summary>
public class BringBackNeedsWordsTests : PlantPageTestSupport
{
    [Fact]
    public async Task The_composer_shows_bring_it_back_only_when_there_are_words()
    {
        var plant = await AddPlantAsync("Monstera");
        var page = PlantPage(plant.Id);
        await OpenComposerAsync(page);

        Assert.Empty(page.FindAll(".bring-back"));

        TypeText(page, ".composer-sheet textarea", "A new leaf");
        Assert.Single(page.FindAll(".bring-back"));

        TypeText(page, ".composer-sheet textarea", "   ");
        Assert.Empty(page.FindAll(".bring-back"));
    }

    [Fact]
    public async Task A_choice_made_in_the_composer_is_kept_when_the_words_are_deleted_and_typed_again()
    {
        var plant = await AddPlantAsync("Monstera");
        var page = PlantPage(plant.Id);
        await OpenComposerAsync(page);

        TypeText(page, ".composer-sheet textarea", "A new leaf");
        await page.Find(".bring-back button").ClickAsync();
        Assert.Single(page.FindAll(".bring-back select"));

        TypeText(page, ".composer-sheet textarea", "");
        Assert.Empty(page.FindAll(".bring-back"));

        TypeText(page, ".composer-sheet textarea", "A new leaf again");
        Assert.Single(page.FindAll(".bring-back select"));
    }

    [Fact]
    public async Task The_editor_of_a_note_with_words_shows_bring_it_back_and_hides_it_when_they_are_deleted()
    {
        var plant = await AddPlantAsync("Monstera");
        var note = await AddNoteAsync(plant, "A new leaf");
        var page = PlantPage(plant.Id);
        await OpenEditorAsync(page, note.Id);

        Assert.Single(page.FindAll(".entry-editor .bring-back"));

        TypeText(page, ".entry-editor textarea", "");
        Assert.Empty(page.FindAll(".entry-editor .bring-back"));
    }

    [Fact]
    public async Task A_note_of_only_photos_offers_it_until_its_day_is_changed()
    {
        var plant = await AddPlantAsync("Monstera");
        var note = await AddPhotoNoteAsync(plant, null);
        var page = PlantPage(plant.Id);
        await OpenEditorAsync(page, note.Id);

        Assert.Single(page.FindAll(".entry-editor .bring-back"));

        // Corrected, it is saved as an entry of photos, which never comes back
        page.Find(".entry-editor input[type=date]").Change("2026-06-10");
        Assert.Empty(page.FindAll(".entry-editor .bring-back"));
    }

    [Fact]
    public async Task A_note_with_photos_stops_offering_it_when_its_words_are_deleted()
    {
        var plant = await AddPlantAsync("Monstera");
        var note = await AddPhotoNoteAsync(plant, "A new leaf");
        var page = PlantPage(plant.Id);
        await OpenEditorAsync(page, note.Id);

        Assert.Single(page.FindAll(".entry-editor .bring-back"));

        TypeText(page, ".entry-editor textarea", "");
        Assert.Empty(page.FindAll(".entry-editor .bring-back"));
    }

    private async Task<TimelineEntry> AddPhotoNoteAsync(Plant plant, string? text)
    {
        var moment = new DateTimeOffset(Today.AddDays(-1).ToDateTime(TimeOnly.MinValue), TimeSpan.Zero);
        var photo = new Photo { SubjectType = SubjectType.Plant, SubjectId = plant.Id, TakenAt = moment };
        await PhotoStore.AddAsync(photo);
        var note = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Note,
            OccurredAt = moment,
            Text = text,
            PhotoIds = [photo.Id]
        };
        await TimelineStore.AddAsync(note);
        return note;
    }

    private static async Task OpenComposerAsync(IRenderedComponent<PlantPage> page)
    {
        var noteButton = page.FindAll(".page-dock button").Single(b => b.TextContent.Trim() == "Note");
        await noteButton.ClickAsync();
        await page.Find(".composer-more").ClickAsync();
    }

    private static async Task OpenEditorAsync(IRenderedComponent<PlantPage> page, Guid entryId)
    {
        await page.Find($"#entry-{entryId} .entry-action").ClickAsync();
        await page.Find(".sheet-actions .sheet-action").ClickAsync();
    }

    private static void TypeText(IRenderedComponent<PlantPage> page, string selector, string text) =>
        page.Find(selector).Input(text);
}
