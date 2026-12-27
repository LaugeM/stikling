using Bunit;
using Microsoft.AspNetCore.Components;
using Stikling.Core;
using Stikling.Web.Components;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Stocktake;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class PlantPageTests : PlantPageTestSupport
{
    [Fact]
    public async Task A_failed_cover_change_is_not_just_a_failed_history_refresh()
    {
        var plant = await AddPlantAsync("Ada");
        var photo = new Photo { SubjectType = SubjectType.Plant, SubjectId = plant.Id };
        await PhotoStore.AddAsync(photo);
        var attempted = false;
        var page = Render<RecordBoundary>(p => p
            .AddCascadingValue(new RouteData(typeof(Timeline), new Dictionary<string, object?>()))
            .AddCascadingValue(Editor)
            .AddChildContent<Timeline>(t => t
                .Add(c => c.SubjectType, SubjectType.Plant)
                .Add(c => c.SubjectId, plant.Id)
                .Add(c => c.CoverPhotoId, photo.Id)
                .Add(c => c.OnCoverChanged, (Guid? _) =>
                {
                    attempted = true;
                    throw new UnreadableRecordException("plants");
                })));
        var viewer = page.FindComponent<PhotoViewer>();
        await page.InvokeAsync(() => viewer.Instance.OnSetReference.InvokeAsync(photo));

        Assert.True(attempted);
        Assert.True(photo.IsReference);
        Assert.Contains("couldn't be finished", page.Find(".record-notice").TextContent);
    }

    [Fact]
    public async Task The_menu_has_eight_rows_for_an_editor()
    {
        var plant = await AddPlantAsync("Monstera");
        var page = PlantPage(plant.Id);

        await page.Find(".dock-more").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());

        var rows = page.FindAll(".sheet-actions > li");
        Assert.Equal(8, rows.Count);
        Assert.Equal("Edit", rows[0].QuerySelector("b")!.TextContent.Trim());
        Assert.Equal(
            ["Share and print", "Health", "Flower, new leaf, rest", "Pot", "Crossing and swapping", "Add a file", "It's not here any more"],
            rows.Skip(1).Select(row => row.QuerySelector("b")!.TextContent.Trim()));
    }

    [Fact]
    public async Task A_row_with_more_opens_its_short_list_with_a_way_back()
    {
        var plant = await AddPlantAsync("Monstera");
        var page = PlantPage(plant.Id);

        await page.Find(".dock-more").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());
        var rows = page.FindAll(".sheet-actions > li");
        await rows[1].QuerySelector("button")!.ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());

        var second = page.FindAll(".sheet-actions > li");
        Assert.Equal("Back", second[0].QuerySelector("b")!.TextContent.Trim());
        Assert.Equal("Share", second[1].QuerySelector("b")!.TextContent.Trim());
    }

    [Fact]
    public async Task An_open_pest_case_is_a_card_that_leads_to_logging_a_treatment()
    {
        var plant = await AddPlantAsync("Monstera");
        var pestCase = await AddPestCaseAsync(plant, Pest.SpiderMites, startedDaysAgo: 3);

        var page = PlantPage(plant.Id);

        var card = page.Find(".pest-case-card");
        Assert.Equal("Spider mites", card.QuerySelector(".pest-case-name")!.TextContent.Trim());
        Assert.Equal($"pests/{pestCase.Id}", card.QuerySelector(".pest-case-name a")!.GetAttribute("href"));
        Assert.Equal($"pests/{pestCase.Id}?log=true", card.QuerySelector(".pest-case-action")!.GetAttribute("href"));
        Assert.Equal("Log treatment", card.QuerySelector(".pest-case-action")!.TextContent.Trim());
    }

    [Fact]
    public async Task A_line_the_app_wrote_is_one_quiet_line_with_nothing_to_delete()
    {
        var plant = await AddPlantAsync("Monstera");
        var change = await AddChangeAsync(plant, "Moved from Kitchen to Living room");
        var note = await AddNoteAsync(plant, "A new leaf");

        var page = PlantPage(plant.Id);

        // The note keeps its card and its one button; the change is a quiet line with no entry of its own
        Assert.Empty(page.FindAll($"#entry-{change.Id}"));
        Assert.Single(page.FindAll(".timeline-auto"));
        Assert.Equal("Moved from Kitchen to Living room", page.Find(".timeline-auto").TextContent.Trim());
        Assert.NotEmpty(page.FindAll($"#entry-{note.Id}"));
        Assert.Single(page.FindAll($"#entry-{note.Id} .entry-action"));
    }

    [Fact]
    public async Task An_entry_and_its_photo_are_deleted_at_the_same_time_after_a_fast_clock()
    {
        var plant = await AddPlantAsync("Monstera");
        var photo = new Photo
        {
            SubjectType = SubjectType.Plant, SubjectId = plant.Id, TakenAt = Clock.GetUtcNow().AddDays(-1),
            UpdatedAt = Clock.GetUtcNow().AddHours(3)
        };
        await PhotoStore.AddAsync(photo);
        var entry = await AddNoteAsync(plant, "A new leaf");
        entry.PhotoIds = [photo.Id];
        entry.UpdatedAt = Clock.GetUtcNow().AddMinutes(160);
        var page = PlantPage(plant.Id);

        await page.Find($"#entry-{entry.Id} .entry-action").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());
        await page.FindAll(".sheet-action").Single(b => b.TextContent.Trim() == "Delete").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());
        await page.Find(".entry-confirm .btn-danger").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());

        Assert.Equal(Clock.GetUtcNow().AddHours(3).AddTicks(1), photo.DeletedAt);
        Assert.Equal(photo.DeletedAt, entry.DeletedAt);
        Assert.Equal(entry.DeletedAt, entry.UpdatedAt);
    }

    [Fact]
    public async Task A_photo_deleted_earlier_does_not_give_its_time_to_the_entry_deleted_now()
    {
        var plant = await AddPlantAsync("Monstera");
        var ahead = Clock.GetUtcNow().AddHours(3);
        var photo = new Photo { SubjectType = SubjectType.Plant, SubjectId = plant.Id, TakenAt = Clock.GetUtcNow().AddDays(-1) };
        await PhotoStore.AddAsync(photo);
        photo.UpdatedAt = ahead;
        photo.DeletedAt = ahead;
        var entry = await AddNoteAsync(plant, "A new leaf");
        entry.PhotoIds = [photo.Id];
        var page = PlantPage(plant.Id);

        await page.Find($"#entry-{entry.Id} .entry-action").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());
        await page.FindAll(".sheet-action").Single(b => b.TextContent.Trim() == "Delete").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());
        await page.Find(".entry-confirm .btn-danger").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());

        Assert.NotNull(entry.DeletedAt);
        Assert.True(entry.DeletedAt < ahead);
    }

    [Fact]
    public async Task A_gone_plants_menu_lets_an_editor_delete_it_after_asking()
    {
        var plant = await AddGonePlantAsync("Monstera");
        var page = PlantPage(plant.Id);

        await page.Find(".dock-more").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());
        await page.Find(".sheet-action.danger").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());

        var ask = page.Find(".sheet-confirm");
        Assert.Contains("Monstera", ask.TextContent);
        Assert.Equal("Delete", ask.QuerySelector(".btn-danger")!.TextContent.Trim());
    }

    [Fact]
    public async Task A_plant_seen_in_a_stocktake_shows_the_day_it_was_last_seen()
    {
        var plant = await AddPlantAsync("Monstera");
        var seen = Today.AddDays(-5);
        await StocktakeStore.SaveAsync(new StocktakeEntry { PlantId = plant.Id, On = seen, Answer = StocktakeAnswer.Here });

        var page = PlantPage(plant.Id);

        var line = page.FindAll(".profile-facts").SingleOrDefault(p => p.TextContent.Contains("Last seen"));
        Assert.NotNull(line);
        Assert.Equal($"Last seen {Labels.Date(seen)}", line!.TextContent.Trim());
    }

    [Fact]
    public async Task A_plant_only_marked_cant_find_it_shows_no_last_seen_line()
    {
        var plant = await AddPlantAsync("Monstera");
        await StocktakeStore.SaveAsync(new StocktakeEntry
        {
            PlantId = plant.Id, On = Today, Answer = StocktakeAnswer.NotFound
        });

        var page = PlantPage(plant.Id);

        Assert.DoesNotContain(page.FindAll(".profile-facts"), p => p.TextContent.Contains("Last seen"));
    }

    [Fact]
    public async Task A_plant_never_in_a_stocktake_shows_no_last_seen_line()
    {
        var plant = await AddPlantAsync("Monstera");
        var page = PlantPage(plant.Id);

        Assert.DoesNotContain(page.FindAll(".profile-facts"), p => p.TextContent.Contains("Last seen"));
    }
}
