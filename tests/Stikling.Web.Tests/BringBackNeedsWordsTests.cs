using Bunit;
using Stikling.Core.Models;
using PlantPage = Stikling.Web.Pages.PlantDetail;

namespace Stikling.Web.Tests;

/// <summary>
/// "Bring it back" belongs to a note with words or photos. The composer offers it once there are
/// words, and the editor of a note offers it only while the note has words or photos.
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
    public async Task The_editor_of_a_note_without_words_but_with_a_photo_still_shows_bring_it_back()
    {
        var plant = await AddPlantAsync("Monstera");
        var photo = new Photo
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            TakenAt = new DateTimeOffset(2026, 6, 1, 10, 0, 0, TimeSpan.Zero)
        };
        await PhotoStore.AddAsync(photo);
        // A note of photos alone, the way the composer saves one: no words, the photo on the entry
        var note = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Note,
            OccurredAt = new DateTimeOffset(Today.AddDays(-1).ToDateTime(TimeOnly.MinValue), TimeSpan.Zero),
            PhotoIds = [photo.Id]
        };
        await TimelineStore.AddAsync(note);
        var page = PlantPage(plant.Id);
        await OpenEditorAsync(page, note.Id);

        Assert.Single(page.FindAll(".entry-editor .bring-back"));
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
