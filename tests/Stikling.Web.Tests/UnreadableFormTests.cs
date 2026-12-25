using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core;
using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;
using Stikling.Web.Components;
using Stikling.Web.Services;

using PlantEditPage = Stikling.Web.Pages.PlantEdit;
using PlantPageComponent = Stikling.Web.Pages.PlantDetail;

namespace Stikling.Web.Tests;

/// <summary>Forms and the note composer while a record in the browser's database can't be read.</summary>
public class UnreadableFormTests : FormPageTestSupport
{
    private static readonly UnreadableRecordException Unreadable = new(RecordKinds.Plants.Name);

    private IRenderedComponent<RecordBoundary> Open<T>(Guid id) where T : IComponent
    {
        var route = new RouteData(typeof(T), new Dictionary<string, object?> { ["Id"] = id });
        return Render<RecordBoundary>(p => p.AddCascadingValue(route).AddCascadingValue(Editor)
            .Add(c => c.ChildContent, (RenderFragment)(builder =>
            {
                builder.OpenComponent<T>(0);
                builder.AddAttribute(1, "Id", id);
                builder.CloseComponent();
            })));
    }

    [Fact]
    public async Task A_form_whose_save_meets_a_bad_record_keeps_what_was_typed_and_says_why()
    {
        var plants = FailingRepository.Over<IPlantRepository>(PlantStore, out var control);
        Services.AddSingleton(plants);
        Services.AddSingleton(new PlantService(plants, TimelineStore, Clock));
        var plant = await AddPlantAsync("Monstera");
        var page = Open<PlantEditPage>(plant.Id);
        page.WaitForAssertion(() => page.Find("form"));
        var field = page.FindAll("input").First(input => input.GetAttribute("value") == "Monstera");
        await field.InputAsync(new ChangeEventArgs { Value = "Typed just now" });

        // Sync has brought something this version can't read
        control.Error = Unreadable;
        await page.Find("form").SubmitAsync();

        page.WaitForAssertion(() => Assert.Contains("can't read one of your saved records", page.Markup));
        Assert.Contains(page.FindAll("input"), input => input.GetAttribute("value") == "Typed just now");
        Assert.Equal("Monstera", (await PlantStore.GetAsync(plant.Id))!.Nickname);
    }

    [Fact]
    public async Task A_plant_whose_feed_cannot_be_read_is_not_opened_for_editing()
    {
        var browser = new UnreadableRecordTests.Browser();
        var feed = Guid.NewGuid();
        browser.Store(RecordKinds.Feeds.Name, $$"""{"id":"{{feed}}","name":"Grow","createdAt":"some day"}""");
        Services.AddScoped(_ => new IndexedDb(browser));
        Services.AddSingleton<IFeedRepository>(new IndexedDbFeedRepository(new IndexedDb(browser), Clock));
        var plant = await AddPlantAsync("Monstera");
        plant.WateringFeedId = feed;
        await PlantStore.SaveAsync(plant);

        var page = Open<PlantEditPage>(plant.Id);

        page.WaitForAssertion(() => Assert.Contains("Supplies", page.Find("[role=alert]").TextContent));
        Assert.Empty(page.FindAll("form, input"));
        Assert.Equal(feed, (await PlantStore.GetAsync(plant.Id))!.WateringFeedId);
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task A_note_that_cannot_be_saved_stays_in_the_open_sheet()
    {
        var plant = await AddPlantAsync("Monstera");
        var timeline = FailingRepository.Over<ITimelineRepository>(TimelineStore, out var control);
        Services.AddSingleton(timeline);
        var composer = Composer(plant);

        control.Error = Unreadable;
        await Save(composer);

        composer.WaitForAssertion(() => Assert.Contains("can't read one of your saved records", composer.Markup));
        Assert.Contains("A new leaf", composer.Markup);
        Assert.Empty(await TimelineStore.GetForAsync(plant.Id));
    }

    [Fact]
    public async Task A_note_that_is_saved_is_not_called_unsaved_when_the_page_cannot_reload()
    {
        var plant = await AddPlantAsync("Monstera");
        var composer = Composer(plant, () => throw Unreadable);

        await Save(composer);

        composer.WaitForAssertion(() => Assert.Contains("page isn't up to date", composer.Find(".record-notice").TextContent));
        Assert.DoesNotContain("Couldn't save", composer.Markup);
        Assert.Single(await TimelineStore.GetForAsync(plant.Id));
    }

    private IRenderedComponent<RecordBoundary> Composer(Plant plant, Func<Task>? added = null)
    {
        EntryComposer? made = null;
        var route = new RouteData(typeof(PlantPageComponent), new Dictionary<string, object?> { ["Id"] = plant.Id });
        var shown = Render<RecordBoundary>(p => p.AddCascadingValue(route).AddCascadingValue(Editor)
            .Add(c => c.ChildContent, (RenderFragment)(builder =>
            {
                builder.OpenComponent<EntryComposer>(0);
                builder.AddAttribute(1, nameof(EntryComposer.SubjectType), SubjectType.Plant);
                builder.AddAttribute(2, nameof(EntryComposer.SubjectId), plant.Id);
                builder.AddAttribute(3, nameof(EntryComposer.PhotoInputId), "photo");
                if (added is not null)
                    builder.AddAttribute(4, nameof(EntryComposer.OnAdded), EventCallback.Factory.Create(this, added));
                builder.AddComponentReferenceCapture(5, composer => made = (EntryComposer)composer);
                builder.CloseComponent();
            })));
        shown.InvokeAsync(() => made!.OpenNote());
        return shown;
    }

    private static async Task Save(IRenderedComponent<RecordBoundary> composer)
    {
        await composer.Find("textarea").InputAsync(new ChangeEventArgs { Value = "A new leaf" });
        await composer.Find(".sheet .btn-primary").ClickAsync(new Microsoft.AspNetCore.Components.Web.MouseEventArgs());
    }
}
