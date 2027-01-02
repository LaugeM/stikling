using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.AspNetCore.Components.Rendering;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Microsoft.JSInterop;
using Stikling.Core.Backup;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Shelves;
using Stikling.Core.Settings;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;
using Stikling.Core.Fields;
using Stikling.Core.Names;
using Stikling.Core;
using Stikling.Web.Components;
using Stikling.Web.Pages;
using Stikling.Web.Services;
using Microsoft.Extensions.Logging.Abstractions;

namespace Stikling.Web.Tests;

/// <summary>A record in IndexedDB that can't be read into its type, like a value a newer version wrote.</summary>
public class UnreadableRecordTests
{
    private const string Good = "11111111-1111-1111-1111-111111111111";
    private const string Bad = "22222222-2222-2222-2222-222222222222";

    private readonly Browser browser = new();
    private readonly Logged log = new();
    private readonly IndexedDb db;

    public UnreadableRecordTests()
    {
        db = new IndexedDb(browser, log);
        browser.Store(RecordKinds.Plants.Name,
            $$"""{"id":"{{Good}}","nickname":"Monstera"}""",
            $$"""{"id":"{{Bad}}","nickname":"A secret name","createdAt":"some day"}""");
    }

    [Fact]
    public async Task A_grow_light_follows_a_room_merge_even_when_only_sync_sees_the_deletion()
    {
        var kept = Guid.Parse(Good);
        var merged = Guid.Parse(Bad);
        browser.Store("places",
            $$"""{"id":"{{kept}}","name":"Kitchen","updatedAt":"2026-01-02T00:00:00Z","createdAt":"2025-01-01T00:00:00Z","deletedAt":"2026-01-01T00:00:00Z","mergedIntoId":"{{merged}}"}""",
            $$"""{"id":"{{merged}}","name":"Old kitchen","updatedAt":"2026-01-02T00:00:00Z","createdAt":"2025-02-01T00:00:00Z","deletedAt":"2026-01-01T00:00:00Z","mergedIntoId":"{{kept}}","DeletedAt":null}""");
        var places = await new IndexedDbPlaceRepository(db, TimeProvider.System).GetPlacesAsync();
        Assert.Equal(kept, Assert.Single(places.Rooms).Id);
        Assert.True(places.IsIn(merged, kept));
    }

    [Fact]
    public async Task Arrival_order_does_not_resurrect_a_synced_tombstone_on_the_stocktake_or_an_edit()
    {
        browser.Store("plants",
            $$"""{"id":"{{Bad}}","nickname":"Deleted","updatedAt":"2026-01-02T00:00:00Z","deletedAt":"2026-01-01T00:00:00Z","DeletedAt":null}""",
            $$"""{"id":"{{Good}}","nickname":"Kept","updatedAt":"2026-01-02T00:00:00Z","DELETEDAT":"2026-01-01T00:00:00Z","deletedAt":null}""");
        var repo = new IndexedDbPlantRepository(db, TimeProvider.System);
        Assert.Equal(Guid.Parse(Good), Assert.Single(await repo.GetAllAsync()).Id);
        Assert.Null(await repo.GetAsync(Guid.Parse(Bad)));
        Assert.True((await repo.GetWithDeletedAsync(Guid.Parse(Bad)))!.IsDeleted);
        Assert.False((await repo.GetWithDeletedAsync(Guid.Parse(Good)))!.IsDeleted);
    }

    [Fact]
    public async Task A_retired_plant_with_an_unreadable_old_flag_does_not_block_live_plants_for_light_history()
    {
        var room = Guid.NewGuid();
        browser.Store("places", $$"""{"id":"{{room}}","name":"Kitchen"}""");
        browser.Store("plants",
            $$"""{"id":"{{Bad}}","nickname":"Deleted","updatedAt":"2026-01-02T00:00:00Z","livesElsewhere":null,"deletedAt":"2026-01-01T00:00:00Z","placeId":"{{room}}"}""",
            $$"""{"id":"{{Good}}","nickname":"Under the light","placeId":"{{room}}"}""");
        var clock = TimeProvider.System;
        var repo = new IndexedDbPlantRepository(db, clock);
        var timeline = new InMemoryTimeline();
        var lights = new GrowLightService(new IndexedDbGrowLightRepository(db, clock), repo,
            new IndexedDbPropagationRepository(db, clock), new IndexedDbPlaceRepository(db, clock), timeline, clock);
        await lights.SaveAsync(new GrowLight { Name = "Lamp", PlaceId = room });

        Assert.Equal(Guid.Parse(Good), Assert.Single(await timeline.GetAllAsync()).SubjectId);
        // It was not repaired, stripped or omitted from normal reads.
        await Assert.ThrowsAsync<UnreadableRecordException>(() => repo.GetAllAsync());
        await Assert.ThrowsAsync<UnreadableRecordException>(() => repo.GetWithDeletedAsync(Guid.Parse(Bad)));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task Only_a_deleted_plant_that_cannot_be_read_is_passed_over_by_shelf_photos_and_the_room_list(bool deleted)
    {
        var deletion = deleted ? ""","updatedAt":"2026-01-02T00:00:00Z","deletedAt":"2026-01-01T00:00:00Z" """ : "";
        browser.Store("plants",
            $$"""{"id":"{{Bad}}","nickname":"Broken","livesElsewhere":null{{deletion}}}""",
            $$"""{"id":"{{Good}}","nickname":"Kept"}""");
        var clock = TimeProvider.System;
        var plants = new IndexedDbPlantRepository(db, clock);
        var propagations = new IndexedDbPropagationRepository(db, clock);
        var places = new IndexedDbPlaceRepository(db, clock);
        var shelf = new ShelfService(new IndexedDbPhotoMarkRepository(db, clock), new InMemoryPhotos(), plants, propagations, places);
        var rooms = new RoomService(places, plants, propagations);
        var view = new ShelfPhotoView(new Photo { SubjectType = SubjectType.Place, SubjectId = Guid.NewGuid() }, null, null, []);

        if (!deleted)
        {
            await Assert.ThrowsAsync<UnreadableRecordException>(() => shelf.GetGroupsAsync());
            await Assert.ThrowsAsync<UnreadableRecordException>(() => shelf.PickListAsync(view, null));
            await Assert.ThrowsAsync<UnreadableRecordException>(() => rooms.GetAllAsync());
            return;
        }

        await shelf.GetGroupsAsync();
        await rooms.GetAllAsync();
        Assert.Equal("Kept", Assert.Single(await shelf.PickListAsync(view, null)).Name);
    }

    [Fact]
    public async Task Another_exception_keeps_the_page_and_reaches_the_renderer()
    {
        await using var context = Context();
        var boundary = Page<Failing>(context, Route<Plants>());

        var seen = Record.Exception(() => boundary.Find("button").Click());

        Assert.Contains("typed text", boundary.Markup);
        Assert.IsType<NullReferenceException>(seen);
    }

    private sealed class Failing : RecordComponent
    {
        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "button");
            builder.AddAttribute(1, "onclick", EventCallback.Factory.Create(this, () => { throw new NullReferenceException("lost"); }));
            builder.AddContent(2, "typed text");
            builder.CloseElement();
        }
    }

    [Fact]
    public async Task Another_exception_later_in_a_handler_keeps_the_page_too()
    {
        await using var context = Context();
        var boundary = Page<FailingLater>(context, Route<Plants>());

        boundary.Find("button").Click();

        Assert.IsType<JSException>(await context.Renderer.UnhandledException.WaitAsync(TimeSpan.FromSeconds(5)));
        Assert.Contains("typed text", boundary.Markup);
        Assert.Empty(boundary.FindAll("[role=alert]"));
    }

    private sealed class FailingLater : RecordComponent
    {
        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "button");
            builder.AddAttribute(1, "onclick", EventCallback.Factory.Create(this, async () =>
            {
                await Task.Yield();
                throw new JSException("The database is full");
            }));
            builder.AddContent(2, "typed text");
            builder.CloseElement();
        }
    }

    [Fact]
    public async Task An_action_that_needs_all_the_records_keeps_the_page_and_says_what_is_wrong()
    {
        await using var context = Context();
        var boundary = Page<ExportButton>(context, Route<BackupAndStorage>(), (nameof(ExportButton.Backup), Backup()));

        boundary.Find("button").Click();

        boundary.WaitForAssertion(() => Assert.Contains("couldn't be finished", boundary.Find("[role=alert]").TextContent));
        Assert.Contains("Export", boundary.Find("button").TextContent);
        Assert.DoesNotContain(browser.Calls, c => c is "download" or "write" or "share");
        Assert.Empty(browser.Written);

        boundary.Find("[role=alert] button").Click();
        Assert.Empty(boundary.FindAll("[role=alert]"));
    }

    [Fact]
    public async Task A_save_that_succeeds_but_cannot_reload_still_says_it_was_saved()
    {
        await using var context = Context();
        var boundary = Page<SavedThenReloadFailed>(context, Route<Plants>());

        boundary.Find("button").Click();

        boundary.WaitForAssertion(() =>
        {
            Assert.Equal("Saved", boundary.Find("[data-result]").TextContent);
            Assert.Contains("page isn't up to date", boundary.Find("[role=alert]").TextContent);
        });
        Assert.DoesNotContain("Couldn't save", boundary.Markup);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(1)]
    [InlineData(2)]
    public async Task Only_committed_writes_in_this_action_count_when_a_later_step_fails(int writes)
    {
        await using var context = Context();
        var boundary = Page<SeveralSteps>(context, Route<Plants>(), (nameof(SeveralSteps.Count), writes));
        await boundary.Find("button").ClickAsync(new());
        Assert.Equal(writes, browser.Written.Count);
        var notice = boundary.Find("[role=alert]").TextContent;
        Assert.Contains(writes == 0 ? "couldn't be finished" : "saved changes", notice);
        if (writes > 0)
            Assert.Contains("Some steps may still be missing", notice);
    }

    private sealed class SeveralSteps : RecordComponent
    {
        [Inject] public IndexedDb Database { get; set; } = default!;
        [Parameter] public int Count { get; set; }

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "button");
            builder.AddAttribute(1, "onclick", EventCallback.Factory.Create(this, SaveAsync));
            builder.CloseElement();
        }

        private async Task SaveAsync()
        {
            for (var i = 0; i < Count; i++)
                await Database.PutAsync(RecordKinds.Plants, new Plant());
            await Task.Yield();
            await Database.GetAllAsync(RecordKinds.Plants);
        }
    }

    private sealed class SavedThenReloadFailed : RecordComponent
    {
        private string? result;

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "button");
            builder.AddAttribute(1, "onclick", EventCallback.Factory.Create(this, SaveAsync));
            builder.AddContent(2, "Save");
            builder.CloseElement();
            builder.OpenElement(3, "p");
            builder.AddAttribute(4, "data-result", "");
            builder.AddContent(5, result);
            builder.CloseElement();
        }

        private async Task SaveAsync()
        {
            await ReloadAfterSaveAsync(() =>
                ReloadAfterSaveAsync(() => Task.FromException(new UnreadableRecordException(RecordKinds.Plants.Name))));
            result = "Saved";
        }
    }

    [Fact]
    public async Task A_child_hears_that_what_it_asked_its_page_to_do_failed()
    {
        await using var context = Context();
        var boundary = Page<Parent>(context, Route<Plants>());

        boundary.Find("button").Click();

        boundary.WaitForAssertion(() => Assert.Single(boundary.FindAll("[role=alert]")));
        Assert.DoesNotContain("Saved", boundary.Markup);
    }

    private sealed class Parent : RecordComponent
    {
        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenComponent<Child>(0);
            builder.AddAttribute(1, nameof(Child.OnSave), EventCallback.Factory.Create(this, async () =>
            {
                await Task.Yield();
                throw new UnreadableRecordException("plants");
            }));
            builder.CloseComponent();
        }
    }

    private sealed class Child : RecordComponent
    {
        [Parameter] public EventCallback OnSave { get; set; }
        private bool saved;

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "button");
            builder.AddAttribute(1, "onclick", EventCallback.Factory.Create(this, async () =>
            {
                await OnSave.InvokeAsync();
                saved = true;
            }));
            builder.AddContent(2, saved ? "Saved" : "Save");
            builder.CloseElement();
        }
    }

    [Fact]
    public async Task A_shorter_view_that_fails_is_made_once_and_its_exception_is_passed_on()
    {
        await using var context = Context();
        var made = 0;
        // Rendering throws an exception that comes before it is done, so this one waits until then
        var rendered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        context.Services.AddScoped<IPlaceRepository>(_ =>
        {
            made++;
            return FailingRepository.Of<IPlaceRepository>(new InvalidOperationException("The shorter view is broken"), rendered.Task);
        });

        var boundary = Page<StrictList>(context, Route<Plants>());
        rendered.SetResult();

        var seen = await context.Renderer.UnhandledException.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal("The shorter view is broken", seen.Message);
        Assert.Equal(1, made);
        // bUnit's own waiting throws the exception again, so this waits by itself
        for (var tries = 0; tries < 100 && !boundary.Markup.Contains("still saved"); tries++)
            await Task.Delay(10);
        Assert.Contains("still saved", boundary.Markup);
    }

    [Fact]
    public async Task A_shorter_view_that_needs_the_bad_record_itself_says_the_page_cannot_be_opened()
    {
        await using var context = Context();
        var made = 0;
        context.Services.AddScoped<IPlaceRepository>(_ =>
        {
            made++;
            return FailingRepository.Of<IPlaceRepository>(new UnreadableRecordException(RecordKinds.Places.Name));
        });

        var boundary = Page<StrictList>(context, Route<Plants>());

        boundary.WaitForAssertion(() => Assert.Contains("can't read everything it needs", boundary.Find("[role=alert]").TextContent));
        Assert.Contains("Rooms", boundary.Find("[role=alert]").TextContent);
        Assert.Equal(1, made);
        Assert.False(context.Renderer.UnhandledException.IsCompleted);
    }

    [Fact]
    public async Task A_page_that_was_left_cannot_replace_the_next_one()
    {
        await using var context = Context();
        var slow = new TaskCompletionSource();
        var host = context.Render<Host>(p => p.Add(c => c.Route, Route<Plants>())
            .Add(c => c.Body, Component<Waiting>((nameof(Waiting.For), slow.Task))));

        host.Render(p => p.Add(c => c.Route, Route<Help>()).Add(c => c.Body, (RenderFragment)(b => b.AddContent(0, "The help page"))));
        slow.SetException(new UnreadableRecordException("plants"));

        await Task.Delay(50);
        Assert.Contains("The help page", host.Markup);
        Assert.Empty(host.FindAll("[role=alert]"));
    }

    [Fact]
    public async Task Another_page_opens_normally_after_a_shorter_view()
    {
        await using var context = Context();
        var starts = 0;
        var host = context.Render<Host>(p => p.Add(c => c.Route, Route<Plants>())
            .Add(c => c.Body, Component<StrictList>((nameof(StrictList.Started), (Action)(() => starts++)))));
        host.WaitForAssertion(() => Assert.Contains("Monstera", host.Find("li a").TextContent));

        host.Render(p => p.Add(c => c.Route, Route<Help>()).Add(c => c.Body, (RenderFragment)(b => b.AddContent(0, "The help page"))));

        Assert.Contains("The help page", host.Markup);
        Assert.Empty(host.FindAll("[role=alert]"));
        // The old page isn't started again on the way
        Assert.Equal(1, starts);
    }

    /// <summary>The route and the page the way App and the layout give them to the boundary.</summary>
    private sealed class Host : ComponentBase
    {
        [Parameter] public RouteData Route { get; set; } = default!;
        [Parameter] public RenderFragment Body { get; set; } = default!;

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenComponent<CascadingValue<RouteData>>(0);
            builder.AddAttribute(1, "Value", Route);
            builder.AddAttribute(2, "ChildContent", (RenderFragment)(inner =>
            {
                inner.OpenComponent<RecordBoundary>(0);
                inner.AddAttribute(1, "ChildContent", (RenderFragment)(body => body.AddContent(0, Body)));
                inner.CloseComponent();
            }));
            builder.CloseComponent();
        }
    }

    private sealed class Waiting : RecordComponent
    {
        [Parameter] public Task For { get; set; } = default!;

        protected override Task OnInitializedAsync() => For;
    }

    [Fact]
    public async Task A_page_in_use_stays_when_a_sync_brings_a_bad_record_and_the_notice_goes_with_it()
    {
        await using var context = Context();
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Good}}","nickname":"Monstera"}""");
        var boundary = Page<UsedList>(context, Route<Plants>());
        boundary.Find("input").Input("half a sentence");

        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Bad}}","createdAt":"some day"}""");
        await boundary.InvokeAsync(context.Services.GetRequiredService<SyncRunner>().NotifyChanged);
        boundary.WaitForAssertion(() => Assert.Contains("isn't up to date", boundary.Find("[role=alert]").TextContent));
        Assert.Equal("half a sentence", boundary.Find("input").GetAttribute("value"));

        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Bad}}","nickname":"Fixed"}""");
        await boundary.InvokeAsync(context.Services.GetRequiredService<SyncRunner>().NotifyChanged);
        boundary.WaitForAssertion(() => Assert.Empty(boundary.FindAll("[role=alert]")));
        Assert.Contains("Fixed", boundary.Markup);
    }

    [Fact]
    public async Task A_reload_after_sync_that_fails_for_another_reason_is_passed_on()
    {
        await using var context = Context();
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Good}}","nickname":"Monstera"}""");
        var boundary = Page<UsedList>(context, Route<Plants>());

        browser.GetAllFails = true;
        await boundary.InvokeAsync(context.Services.GetRequiredService<SyncRunner>().NotifyChanged);

        Assert.IsType<JSException>(await context.Renderer.UnhandledException.WaitAsync(TimeSpan.FromSeconds(5)));
        Assert.Contains("Monstera", boundary.Markup);
    }

    [Fact]
    public async Task Removing_a_failed_sync_reloader_clears_its_notice()
    {
        await using var context = Context();
        browser.Store(RecordKinds.Plants.Name,
            $$"""{"id":"{{Good}}","nickname":"Monstera"}""",
            $$"""{"id":"{{Bad}}","nickname":"Fixed"}""");
        var boundary = Page<UnmountingList>(context, Route<Plants>());
        boundary.Find("[data-touch]").Click();

        browser.Store(RecordKinds.Plants.Name,
            $$"""{"id":"{{Good}}","nickname":"Monstera"}""",
            $$"""{"id":"{{Bad}}","createdAt":"some day"}""");
        await boundary.InvokeAsync(context.Services.GetRequiredService<SyncRunner>().NotifyChanged);
        boundary.WaitForAssertion(() => Assert.Contains("isn't up to date", boundary.Find("[role=alert]").TextContent));

        boundary.Find("[data-remove-reloader]").Click();

        Assert.Empty(boundary.FindAll("[role=alert]"));
    }

    private sealed class UnmountingList : RecordComponent
    {
        [Inject] public IPlantRepository Plants { get; set; } = default!;
        private bool showReloader = true;
        private int touches;
        private string? names;

        protected override async Task OnInitializedAsync() =>
            names = string.Join(", ", (await Plants.GetAllAsync()).Select(plant => plant.Nickname));

        private async Task ReloadAsync() =>
            names = string.Join(", ", (await Plants.GetAllAsync()).Select(plant => plant.Nickname));

        private void TouchPage() => touches++;

        private void RemoveReloader() => showReloader = false;

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            if (showReloader)
            {
                builder.OpenComponent<ReloadOnSync>(0);
                builder.AddAttribute(1, "Reload", EventCallback.Factory.Create(this, ReloadAsync));
                builder.CloseComponent();
            }
            builder.OpenElement(2, "button");
            builder.AddAttribute(3, "data-touch", true);
            builder.AddAttribute(4, "onclick", EventCallback.Factory.Create(this, TouchPage));
            builder.AddContent(5, "Touch");
            builder.CloseElement();
            builder.OpenElement(6, "button");
            builder.AddAttribute(7, "data-remove-reloader", true);
            builder.AddAttribute(8, "onclick", EventCallback.Factory.Create(this, RemoveReloader));
            builder.AddContent(9, "Remove");
            builder.CloseElement();
            builder.AddContent(10, $"{names} {touches}");
        }
    }

    private sealed class UsedList : RecordComponent
    {
        [Inject] public IPlantRepository Plants { get; set; } = default!;
        private string? names;
        private string? text;

        protected override Task OnInitializedAsync() => LoadAsync();

        private async Task LoadAsync() => names = string.Join(", ", (await Plants.GetAllAsync()).Select(p => p.Nickname));

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenComponent<ReloadOnSync>(0);
            builder.AddAttribute(1, "Reload", EventCallback.Factory.Create(this, LoadAsync));
            builder.CloseComponent();
            // The page can reload even if its first card cannot.
            builder.OpenComponent<ReloadOnSync>(6);
            builder.AddAttribute(7, "Reload", EventCallback.Factory.Create(this, () => Task.CompletedTask));
            builder.CloseComponent();
            builder.AddContent(2, names);
            builder.OpenElement(3, "input");
            builder.AddAttribute(4, "value", text);
            builder.AddAttribute(5, "oninput", EventCallback.Factory.Create<ChangeEventArgs>(this, e => text = (string?)e.Value));
            builder.CloseElement();
        }
    }

    private sealed class ExportButton : RecordComponent
    {
        [Parameter] public BackupService Backup { get; set; } = default!;

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "button");
            builder.AddAttribute(1, "onclick", EventCallback.Factory.Create(this, () => Backup.ExportAsync()));
            builder.AddContent(2, "Export");
            builder.CloseElement();
        }
    }

    [Fact]
    public async Task A_failed_page_is_replaced_by_a_read_only_list_and_a_sync_can_recover_it()
    {
        await using var context = Context();
        var boundary = Page<StrictList>(context, Route<Plants>());

        boundary.WaitForAssertion(() => Assert.Contains("Monstera", boundary.Find("li a").TextContent));
        Assert.Empty(boundary.FindAll("input, button"));
        Assert.Single(log.Lines);
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Good}}","nickname":"Readable again"}""");
        await boundary.InvokeAsync(context.Services.GetRequiredService<SyncRunner>().NotifyChanged);
        boundary.WaitForAssertion(() => Assert.Contains("Readable again", boundary.Markup));
        Assert.Empty(boundary.FindAll("[role=alert]"));
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task A_bad_detail_in_a_side_pane_does_not_replace_the_list_and_close_then_another_item_can_open()
    {
        const string second = "33333333-3333-3333-3333-333333333333";
        browser.Store(RecordKinds.Plants.Name,
            $$"""{"id":"{{Good}}","nickname":"Monstera"}""",
            $$"""{"id":"{{second}}","nickname":"Philodendron"}""");
        await using var context = Context();
        var page = Page<PaneHost>(context, Route<Plants>());

        page.WaitForAssertion(() =>
        {
            Assert.Contains("Care", page.Find("[role=alert]").TextContent);
            Assert.Contains("Monstera", page.Markup);
        });
        Assert.Contains("The list stays available", page.Markup);

        page.Find("#close").Click();
        Assert.Empty(page.FindAll("[role=alert]"));
        Assert.Contains("The list stays available", page.Markup);

        page.Find("#next").Click();

        page.WaitForAssertion(() =>
        {
            Assert.Contains("Care", page.Find("[role=alert]").TextContent);
            Assert.Contains("Philodendron", page.Markup);
        });
        Assert.Contains("The list stays available", page.Markup);
    }

    private sealed class PaneHost : ComponentBase
    {
        private Guid? opened = new(Good);

        protected override void BuildRenderTree(RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "p");
            builder.AddAttribute(1, "id", "plant-list");
            builder.AddContent(2, "The list stays available");
            builder.CloseElement();
            builder.OpenElement(3, "button");
            builder.AddAttribute(4, "id", "next");
            builder.AddAttribute(5, "onclick", EventCallback.Factory.Create(this, () =>
                opened = Guid.Parse("33333333-3333-3333-3333-333333333333")));
            builder.AddContent(6, "Open another plant");
            builder.CloseElement();
            builder.OpenElement(7, "button");
            builder.AddAttribute(8, "id", "close");
            builder.AddAttribute(9, "onclick", EventCallback.Factory.Create(this, () => opened = null));
            builder.AddContent(10, "Close");
            builder.CloseElement();
            if (opened is { } id)
            {
                builder.OpenComponent<RecordBoundary>(11);
                builder.SetKey(id);
                builder.AddAttribute(12, nameof(RecordBoundary.RouteOverride), Route<PlantDetail>(id));
                builder.AddAttribute(13, nameof(RecordBoundary.ChildContent), Component<PaneFailure>());
                builder.CloseComponent();
            }
        }
    }

    private sealed class PaneFailure : RecordComponent
    {
        protected override Task OnInitializedAsync() =>
            Task.FromException(new UnreadableRecordException(RecordKinds.CareLogs.Name));
    }

    private sealed class StrictList : RecordComponent
    {
        [Inject] public IPlantRepository Plants { get; set; } = default!;
        [Parameter] public Action? Started { get; set; }
        private string? name;

        protected override async Task OnInitializedAsync()
        {
            Started?.Invoke();
            name = (await Plants.GetAllAsync()).Single().Nickname;
        }

        protected override void BuildRenderTree(RenderTreeBuilder builder) =>
            builder.AddContent(0, name);
    }

    [Fact]
    public async Task Even_a_repository_in_the_display_scope_cannot_write_or_delete()
    {
        await using var context = Context();
        IndexedDb? display = null;
        context.Services.AddScoped<IPlantRepository>(services =>
        {
            display = services.GetRequiredService<IndexedDb>();
            return new IndexedDbPlantRepository(display, TimeProvider.System);
        });
        var page = context.Render<ReadOnlyPage>(p => p.Add(c => c.Route, Route<Plants>()));
        page.WaitForAssertion(() => Assert.Contains("Monstera", page.Markup));

        Assert.NotNull(display);
        var plant = new Plant { Id = new Guid(Good) };
        await Assert.ThrowsAsync<InvalidOperationException>(() => display.PutAsync(RecordKinds.Plants, plant));
        await Assert.ThrowsAsync<InvalidOperationException>(() => display.PutManyAsync(RecordKinds.Plants, [plant]));
        var plants = new IndexedDbPlantRepository(display, TimeProvider.System);
        await Assert.ThrowsAsync<InvalidOperationException>(() => plants.DeleteAsync(plant.Id));
        var sellers = new IndexedDbSellerRepository(display, TimeProvider.System);
        await Assert.ThrowsAsync<InvalidOperationException>(() => sellers.AddAdoptedAsync(new Seller { Name = "Shop" }));
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task Cover_photos_can_be_read_after_a_bad_record_is_replaced()
    {
        var photos = new IndexedDbPhotoRepository(db, TimeProvider.System, null!);
        var covers = new CoverPhotos(photos);
        browser.Store(RecordKinds.Photos.Name, $$"""{"id":"{{Bad}}","takenAt":"broken"}""");
        await Assert.ThrowsAsync<UnreadableRecordException>(covers.EnsureLoadedAsync);
        browser.Store(RecordKinds.Photos.Name, $$"""{"id":"{{Bad}}","isReference":true}""");
        await covers.RefreshAsync();
        await covers.EnsureLoadedAsync();
        Assert.Contains(new Guid(Bad), covers.ReferenceIds);
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task Displaying_the_readable_plants_cannot_supply_a_partial_list_to_numbering()
    {
        await using var context = Context();
        var page = context.Render<ReadOnlyPage>(p => p.Add(c => c.Route, Route<Plants>()));
        page.WaitForAssertion(() => Assert.Contains("Monstera", page.Find("li a").TextContent));
        Assert.Contains("still saved", page.Find("[role=alert]").TextContent);
        Assert.DoesNotContain("secret", page.Markup);
        Assert.Empty(page.FindAll("button, input, form"));

        var numbering = context.Services.GetRequiredService<CollectionNumberService>();
        await Assert.ThrowsAsync<UnreadableRecordException>(async () =>
            await numbering.ApplyAsync(await numbering.PlanAsync()));
        Assert.Empty(browser.Written);
        Assert.Single(log.Lines);
    }

    [Fact]
    public async Task A_broken_line_stays_out_of_the_history_and_cannot_be_deleted()
    {
        browser.Store(RecordKinds.Timeline.Name,
            $$"""{"id":"{{Good}}","subjectId":"{{Good}}","kind":"Note","text":"First leaf"}""",
            $$"""{"id":"{{Bad}}","subjectId":"{{Good}}","kind":"FutureValue","text":"Private"}""");
        await using var context = Context();
        var page = context.Render<ReadOnlyPage>(p => p.Add(c => c.Route, Route<PlantDetail>(new Guid(Good))));
        page.WaitForAssertion(() => Assert.Contains("First leaf", page.Markup));
        Assert.DoesNotContain("Private", page.Markup);

        var timeline = context.Services.GetRequiredService<ITimelineRepository>();
        await Assert.ThrowsAsync<UnreadableRecordException>(() => timeline.DeleteAsync(new Guid(Bad)));
        Assert.Empty(browser.Written);
        Assert.Single(log.Lines);
    }

    [Fact]
    public async Task A_broken_deleted_record_fails_the_whole_repository_read()
    {
        browser.Store(RecordKinds.Plants.Name,
            $$"""{"id":"{{Good}}","nickname":"Monstera"}""",
            $$"""{"id":"{{Bad}}","deletedAt":"2026-01-01T00:00:00Z","status":"FutureValue"}""");

        var plants = new IndexedDbPlantRepository(db, TimeProvider.System);
        await Assert.ThrowsAsync<UnreadableRecordException>(plants.GetAllAsync);
        await Assert.ThrowsAsync<UnreadableRecordException>(() => plants.DeleteAsync(new Guid(Bad)));
        Assert.Single(log.Lines);
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task Today_says_that_what_is_due_may_be_done_and_shows_none_of_it()
    {
        browser.Store(RecordKinds.PestTreatments.Name, $$"""{"id":"{{Bad}}","createdAt":"some day"}""");
        browser.Store(RecordKinds.Plants.Name,
            $$"""{"id":"{{Good}}","nickname":"Monstera","nextRepotOn":"2020-01-01"}""",
            """{"id":"33333333-3333-3333-3333-333333333333","nickname":"Old one","status":"Died"}""");
        await using var context = Context();

        var page = context.Render<ReadOnlyPage>(p => p.Add(c => c.Route, Route<Home>())
            .Add(c => c.Failure, new UnreadableRecordException(RecordKinds.PestTreatments.Name)));

        page.WaitForAssertion(() => Assert.Contains("may already have been done", page.Find("[role=alert]").TextContent));
        Assert.Contains("Pests", page.Find("[role=alert]").TextContent);
        Assert.Equal(["Plants"], page.FindAll("h2").Select(h => h.TextContent));
        // One plant and nothing about it being due. The one that died isn't on Today at all.
        Assert.Equal("Monstera", Assert.Single(page.FindAll("li .item-name")).TextContent);
    }

    [Fact]
    public async Task Rooms_keeps_a_home_left_in_a_move_apart_and_a_room_lists_only_what_stands_there_now()
    {
        const string home = "44444444-4444-4444-4444-444444444444";
        const string old = "55555555-5555-5555-5555-555555555555";
        browser.Store(RecordKinds.Places.Name,
            $$"""{"id":"{{home}}","name":"Living room"}""",
            $$"""{"id":"{{old}}","name":"Old kitchen","leftOn":"2026-05-01"}""",
            $$"""{"id":"{{Bad}}","createdAt":"some day"}""");
        browser.Store(RecordKinds.Plants.Name,
            $$"""{"id":"{{Good}}","nickname":"Monstera","placeId":"{{home}}"}""",
            $$"""{"id":"33333333-3333-3333-3333-333333333333","nickname":"Dead one","status":"Died","placeId":"{{home}}"}""");
        browser.Store(RecordKinds.Propagations.Name,
            $$"""{"id":"66666666-6666-6666-6666-666666666666","nickname":"Done one","stage":"Done","placeId":"{{home}}"}""");
        await using var context = Context();
        context.Services.AddScoped<RoomService>();

        var rooms = context.Render<ReadOnlyPage>(p => p.Add(c => c.Route, Route<Rooms>()));
        rooms.WaitForAssertion(() => Assert.Equal(2, rooms.FindAll("section").Count));
        Assert.Equal("Living room", rooms.FindAll("section")[0].QuerySelector("li")!.TextContent.Trim());
        Assert.Contains("Before the move", rooms.FindAll("section")[1].TextContent);
        Assert.Contains("Old kitchen", rooms.FindAll("section")[1].TextContent);

        var room = context.Render<ReadOnlyPage>(p => p.Add(c => c.Route, Route<RoomPage>(new Guid(home))));
        room.WaitForAssertion(() => Assert.Contains("Monstera", room.Markup));
        Assert.DoesNotContain("Dead one", room.Markup);
        Assert.DoesNotContain("Done one", room.Markup);
    }

    [Fact]
    public async Task Plants_that_are_gone_are_under_their_own_heading()
    {
        browser.Store(RecordKinds.Plants.Name,
            $$"""{"id":"{{Good}}","nickname":"Monstera"}""",
            $$"""{"id":"66666666-6666-6666-6666-666666666666","nickname":"Potted one","pottedWithPlantId":"{{Good}}"}""",
            """{"id":"77777777-7777-7777-7777-777777777777","nickname":"Elsewhere","livesElsewhere":true,"livesWith":"Grandma"}""",
            """{"id":"33333333-3333-3333-3333-333333333333","nickname":"Dead one","status":"Died"}""",
            $$"""{"id":"{{Bad}}","createdAt":"some day"}""");
        await using var context = Context();
        var page = context.Render<ReadOnlyPage>(p => p.Add(c => c.Route, Route<Plants>()));

        page.WaitForAssertion(() => Assert.Equal(2, page.FindAll("section").Count));
        Assert.DoesNotContain("Dead one", page.FindAll("section")[0].TextContent);
        Assert.Contains("Monstera", page.FindAll("section")[0].TextContent);
        Assert.Contains("Potted one", page.FindAll("section")[0].TextContent);
        Assert.Contains("Potted with Monstera", page.FindAll("section")[0].TextContent);
        Assert.Contains("Lives with Grandma", page.FindAll("section")[0].TextContent);
        Assert.Equal("Gone", page.FindAll("section")[1].QuerySelector("h2")!.TextContent);
        Assert.Contains("Dead one", page.FindAll("section")[1].TextContent);
    }

    [Fact]
    public async Task A_shorter_view_reads_an_edit_from_another_tab_even_when_a_record_is_still_bad()
    {
        await using var context = Context();
        var source = context.Services.GetRequiredService<IndexedDb>();
        await Assert.ThrowsAsync<UnreadableRecordException>(() => source.GetAllAsync(RecordKinds.Plants));
        browser.Store("plants", $$"""{"id":"{{Good}}","nickname":"Edited elsewhere"}""",
            $$"""{"id":"{{Bad}}","createdAt":"some day"}""");

        var page = context.Render<ReadOnlyPage>(p => p.Add(c => c.Route, Route<Plants>()));
        page.WaitForAssertion(() => Assert.Contains("Edited elsewhere", page.Markup));
        Assert.DoesNotContain("Monstera", page.Markup);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task Sync_cannot_unlock_a_skipped_or_still_unreadable_record(bool skipped)
    {
        browser.Store("plants", $$"""{"id":"{{Good}}","createdAt":"bad"}""",
            $$"""{"id":"{{Bad}}","createdAt":"bad"}""");
        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAllAsync(RecordKinds.Plants));

        ServerCopy Copy(string id, string date) => new(JsonSerializer.SerializeToElement(new
        {
            id, createdAt = date, updatedAt = "2026-01-01T00:00:00Z"
        }), null);
        const string valid = "2026-01-01T00:00:00Z";
        browser.Skip = skipped ? Bad : null;
        await new IndexedDbSyncStore(browser).SaveFromServerAsync("plants",
            [Copy(Good, valid), Copy(Bad, skipped ? valid : "bad again")]);

        var plants = new IndexedDbPlantRepository(db, TimeProvider.System);
        async Task ProtectedAsync()
        {
            await Assert.ThrowsAsync<UnreadableRecordException>(() => plants.DeleteAsync(new Guid(Bad)));
            await Assert.ThrowsAsync<UnreadableRecordException>(() =>
                db.PutAsync(RecordKinds.Plants, new Plant { Id = new Guid(Bad) }));
        }
        await ProtectedAsync();
        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAllAsync(RecordKinds.Plants));
        await plants.DeleteAsync(new Guid(Good));
        await ProtectedAsync();
        Assert.Equal(["saveFromServer", "put"], browser.Written);
    }

    [Fact]
    public async Task A_record_that_reads_again_can_be_deleted()
    {
        var plants = new IndexedDbPlantRepository(db, TimeProvider.System);
        await Assert.ThrowsAsync<UnreadableRecordException>(plants.GetAllAsync);
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Bad}}","nickname":"Fixed"}""");
        await plants.GetAllAsync();
        await plants.DeleteAsync(new Guid(Bad));
        Assert.NotEmpty(browser.Written);
    }

    [Fact]
    public async Task A_healthy_store_still_uses_only_the_typed_read_even_with_null_tags()
    {
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Good}}","nickname":"Monstera","tags":null}""");
        var plants = await db.GetAllAsync(RecordKinds.Plants);
        Assert.Empty(PlantTags.InUse(plants));
        Assert.Equal(1, browser.Reads);
        Assert.Empty(log.Lines);
    }

    [Fact]
    public async Task A_record_is_logged_once_without_what_it_says()
    {
        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAllAsync(RecordKinds.Plants));
        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAsync(RecordKinds.Plants, new Guid(Bad)));

        var line = Assert.Single(log.Lines);
        Assert.Contains(Bad, line);
        Assert.Contains(RecordKinds.Plants.Name, line);
        Assert.Contains(nameof(JsonException), line);
        Assert.DoesNotContain("secret", line);
        Assert.DoesNotContain("some day", line);
    }

    [Fact]
    public async Task A_database_failure_is_not_retried_as_a_decoding_error()
    {
        browser.GetAllFails = true;
        await Assert.ThrowsAsync<JSException>(() => db.GetAllAsync(RecordKinds.Plants));
        Assert.Equal(1, browser.Reads);
        Assert.Empty(log.Lines);
    }

    [Fact]
    public async Task A_record_left_out_is_not_written_over()
    {
        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAllAsync(RecordKinds.Plants));
        var plants = new IndexedDbPlantRepository(db, TimeProvider.System);
        await Assert.ThrowsAsync<UnreadableRecordException>(() => plants.DeleteAsync(new Guid(Bad)));
        var made = new Plant { Id = new Guid(Bad), Nickname = "Another" };

        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.PutAsync(RecordKinds.Plants.Name, made));
        await Assert.ThrowsAsync<UnreadableRecordException>(() =>
            db.PutManyAsync<Plant>(RecordKinds.Plants.Name, [new Plant(), made]));

        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task It_can_be_written_once_it_reads_again()
    {
        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAllAsync(RecordKinds.Plants));
        // Sync has brought a version this app reads
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Bad}}","nickname":"Fixed"}""");

        await db.PutAsync(RecordKinds.Plants.Name, new Plant { Id = new Guid(Bad) });

        Assert.Equal("put", Assert.Single(browser.Written));
    }

    [Fact]
    public async Task No_backup_is_made()
    {
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Good}}","nickname":"Monstera"}""");
        browser.Store(RecordKinds.Photos.Name, $$"""{"id":"{{Bad}}","takenAt":"broken"}""");
        var backup = Backup();

        await Assert.ThrowsAsync<UnreadableRecordException>(() => backup.ExportAsync());

        Assert.DoesNotContain(browser.Calls, c => c is "download" or "write" or "share");
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task Backup_page_opens_and_explains_when_a_photo_record_cannot_be_read()
    {
        browser.Store(RecordKinds.Photos.Name, $$"""{"id":"{{Bad}}","takenAt":"broken"}""");
        await using var context = BackupContext();

        var page = context.Render<BackupAndStorage>();

        page.WaitForAssertion(() =>
        {
            Assert.Contains("Backup", page.Find("h1").TextContent);
            Assert.Contains("can't list or download photos", page.Find("[role=alert]").TextContent);
        });
        Assert.DoesNotContain("No photos yet", page.Markup);
        Assert.Contains(page.FindAll("button"), button =>
            button.TextContent.Contains("Download photos", StringComparison.Ordinal) && button.HasAttribute("disabled"));

        page.FindAll("button").Single(button =>
            button.TextContent.Contains("Save a backup", StringComparison.Ordinal)).Click();
        page.WaitForAssertion(() => Assert.Contains("No backup was saved", page.Markup));
        Assert.DoesNotContain(browser.Calls, call => call is "download" or "write");
    }

    [Fact]
    public async Task A_bad_record_in_a_later_store_stops_restore_before_even_a_pot_is_written()
    {
        await Assert.ThrowsAsync<UnreadableRecordException>(() => Backup().ImportAsync(BackupFile(), saveFirst: false));
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task A_healthy_restore_reads_each_store_once_before_writing()
    {
        browser.Store(RecordKinds.Plants.Name);
        var summary = await Backup().ImportAsync(BackupFile(), saveFirst: false);
        Assert.Equal(2, summary.Added);
        Assert.Equal(BackupData.RestoreOrder.Count, browser.Reads);
        Assert.True(browser.Calls.LastIndexOf("getAll") < browser.Calls.IndexOf("commitRestore"));
    }

    private static MemoryStream BackupFile()
    {
        var zip = new MemoryStream();
        using (var archive = new ZipArchive(zip, ZipArchiveMode.Create, leaveOpen: true))
        using (var writer = new StreamWriter(archive.CreateEntry("data.json").Open(), new UTF8Encoding(false)))
            writer.Write($$"""{"app":"Stikling","version":1,"pots":[{"id":"{{Good}}","name":"Blue"}],"plants":[{"id":"{{Bad}}","nickname":"From the backup"}]}""");
        zip.Position = 0;

        return zip;
    }

    private static RouteData Route<T>(Guid? id = null) =>
        new(typeof(T), new Dictionary<string, object?> { ["Id"] = id });

    private static IRenderedComponent<RecordBoundary> Page<T>(BunitContext context, RouteData route, params (string, object)[] parameters)
        where T : IComponent =>
        context.Render<RecordBoundary>(p => p.AddCascadingValue(route).Add(c => c.ChildContent, Component<T>(parameters)));

    private static RenderFragment Component<T>(params (string Name, object Value)[] parameters) where T : IComponent => builder =>
    {
        builder.OpenComponent<T>(0);
        foreach (var (name, value) in parameters)
            builder.AddAttribute(1, name, value);
        builder.CloseComponent();
    };

    private BunitContext Context()
    {
        var context = new BunitContext();
        context.Services.AddSingleton(TimeProvider.System);
        context.Services.AddSingleton(Sync());
        context.Services.AddScoped(_ => new IndexedDb(browser, log));
        context.Services.AddScoped<IPlantRepository, IndexedDbPlantRepository>();
        context.Services.AddScoped<IPropagationRepository, IndexedDbPropagationRepository>();
        context.Services.AddScoped<IPlaceRepository, IndexedDbPlaceRepository>();
        context.Services.AddScoped<ITimelineRepository>(sp =>
            new IndexedDbTimelineRepository(sp.GetRequiredService<IndexedDb>(), TimeProvider.System, null!));
        context.Services.AddScoped<CollectionNumberService>();
        return context;
    }

    private BunitContext BackupContext()
    {
        var context = new BunitContext();
        var files = new DeviceFiles(browser);
        var folder = new BackupFolder(browser);
        var settings = new SettingsService(EmptyRepository.Of<ISettingsRepository>());
        var plants = EmptyRepository.Of<IPlantRepository>();
        var propagations = EmptyRepository.Of<IPropagationRepository>();
        var places = EmptyRepository.Of<IPlaceRepository>();
        var collections = new CollectionsService(files, null!, null!, null!, null!, browser);
        var sync = Sync();
        var backup = new BackupService(db, null!, null!, sync, files, folder, collections, TimeProvider.System);

        context.Services.AddSingleton<IJSRuntime>(browser);
        context.Services.AddSingleton<ILogger<IndexedDb>>(log);
        context.Services.AddSingleton<ILogger<BackupAndStorage>>(NullLogger<BackupAndStorage>.Instance);
        context.Services.AddSingleton(TimeProvider.System);
        context.Services.AddSingleton(files);
        context.Services.AddSingleton(folder);
        context.Services.AddSingleton(collections);
        context.Services.AddSingleton(sync);
        context.Services.AddSingleton(backup);
        context.Services.AddSingleton<AccountService>(services =>
            new AccountService(browser, services.GetRequiredService<NavigationManager>(), files, new AccountSettings(null, null, null)));
        context.Services.AddSingleton(new SettingsService(EmptyRepository.Of<ISettingsRepository>()));
        context.Services.AddSingleton(new ThemeService(browser, settings));
        context.Services.AddSingleton(new LookService(browser, settings));
        context.Services.AddSingleton<LanguageService>(services =>
            new LanguageService(browser, settings, services.GetRequiredService<NavigationManager>(), null!));
        context.Services.AddSingleton(new DisplayPreferences(settings));
        context.Services.AddSingleton(new PlantNameService(null!, plants, propagations, settings, null!));
        context.Services.AddSingleton(new OwnFieldService(null!, plants));
        context.Services.AddSingleton(new RoomService(places, plants, propagations));
        context.Services.AddSingleton(new CoverPhotos(EmptyRepository.Of<IPhotoRepository>()));
        context.Services.AddSingleton<IPlantRepository>(plants);
        context.Services.AddSingleton<IPropagationRepository>(propagations);
        context.Services.AddSingleton(db);
        return context;
    }

    private static SyncRunner Sync() => new(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!,
        null!, null!, null!, null!, null!, new Adoption([], (_, _) => { }), null!, TimeProvider.System);

    private BackupService Backup() =>
        new(db, null!, null!, Sync(), new DeviceFiles(browser), new BackupFolder(browser),
            new CollectionsService(new DeviceFiles(browser), null!, null!, null!, null!, browser), TimeProvider.System);

    private sealed class Logged : ILogger<IndexedDb>
    {
        public List<string> Lines { get; } = [];

        public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;

        public bool IsEnabled(LogLevel logLevel) => true;

        public void Log<TState>(LogLevel logLevel, EventId eventId, TState state, Exception? exception,
            Func<TState, Exception?, string> formatter) => Lines.Add(formatter(state, exception) + exception);
    }

    /// <summary>The browser with db.js: records are kept as JSON and read into their types as Blazor does it.</summary>
    internal sealed class Browser : IJSRuntime, IJSObjectReference
    {
        private static readonly JsonSerializerOptions Web = new() { PropertyNamingPolicy = JsonNamingPolicy.CamelCase, PropertyNameCaseInsensitive = true };
        private readonly Dictionary<string, List<string>> stores = [];

        public List<string> Calls { get; } = [];
        public List<string> Written { get; } = [];

        /// <summary>The records saved one at a time, as they were handed to db.js.</summary>
        public List<object?> Put { get; } = [];

        public int Reads { get; private set; }
        public string? Skip { get; set; }

        /// <summary>The read of a whole store fails, though every record in it can be read.</summary>
        public bool GetAllFails { get; set; }

        public void Store(string store, params string[] records) => stores[store] = [.. records];

        private List<string> Stored(object? store) => stores.GetValueOrDefault((string)store!) ?? [];

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args)
        {
            Calls.Add(identifier);
            switch (identifier)
            {
                case "import" or "restoreSnapshot":
                    return ValueTask.FromResult((TValue)(object)this);
                case "getAll":
                    Reads++;
                    if (GetAllFails)
                        return ValueTask.FromException<TValue>(new JSException("The database is closing"));
                    var all = $"[{string.Join(",", Stored(args![0]))}]";
                    return Read<TValue>(all);
                // db.js takes a store and an id, unlike the other modules' gets
                case "get" when args!.Length == 2:
                    var id = args![1]!.ToString()!;
                    return Read<TValue>(Stored(args[0]).FirstOrDefault(r => r.Contains(id)) ?? "null");
                case "put" or "putMany" or "commitRestore":
                    Written.Add(identifier);
                    if (identifier == "put")
                        Put.Add(args![1]);
                    return ValueTask.FromResult(default(TValue)!);
                case "saveFromServer":
                    var store = (string)args![0]!;
                    var current = Stored(store);
                    foreach (var copy in (IReadOnlyList<ServerCopy>)args[1]!)
                    {
                        var incomingId = copy.Data.GetProperty("id").GetString();
                        if (incomingId == Skip)
                            continue;
                        current.RemoveAll(record =>
                        {
                            using var existing = JsonDocument.Parse(record);
                            return existing.RootElement.TryGetProperty("id", out var existingId)
                                && existingId.GetString() == incomingId;
                        });
                        current.Add(copy.Data.GetRawText());
                    }
                    Written.Add(identifier);
                    return ValueTask.FromResult(default(TValue)!);
                default:
                    return ValueTask.FromResult(default(TValue)!);
            }
        }

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
            InvokeAsync<TValue>(identifier, args);

        public ValueTask DisposeAsync() => ValueTask.CompletedTask;

        private static ValueTask<TValue> Read<TValue>(string json)
        {
            try
            {
                return ValueTask.FromResult(JsonSerializer.Deserialize<TValue>(json, Web)!);
            }
            catch (JsonException e)
            {
                return ValueTask.FromException<TValue>(new JSException(e.Message, e));
            }
        }
    }
}
