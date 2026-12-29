using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.JSInterop;
using Stikling.Core.Away;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Sync;
using Stikling.Web.Services;
using SitterSheetPage = Stikling.Web.Pages.SitterSheet;

namespace Stikling.Web.Tests;

public class SitterSheetPendingChoicesTests : KeepNewerTestSupport
{
    private const string Room = "Private orchid room", Spot = "Private orchid sill", Note = "Check the blue saucer";
    private readonly HeldStore store;
    private readonly ISitterSheetRepository sheets;
    private readonly BunitJSModuleInterop actions;

    public SitterSheetPendingChoicesTests()
    {
        store = new HeldStore(Stored);
        sheets = new IndexedDbSitterSheetRepository(new IndexedDb(store), Clock);
        Services.AddSingleton<ISitterSheetRepository>(sheets);
        actions = JSInterop.SetupModule("./js/sitter.js");
        actions.Mode = JSRuntimeMode.Loose;
        actions.Setup<string>("shareText", _ => true).SetResult("shared");
    }

    private async Task<IRenderedComponent<SitterSheetPage>> OpenAsync(SheetLayout layout, bool savedSheet = true)
    {
        var room = new Place { Name = Room };
        var spot = new Place { Name = Spot, RoomId = room.Id };
        await Get<IPlaceRepository>().SaveAsync(room);
        await Get<IPlaceRepository>().SaveAsync(spot);
        await Get<IPlantRepository>().SaveAsync(new Plant { Nickname = "Fern", PlaceId = spot.Id, SitterNote = Note });
        await Get<IAwayStretchRepository>().SaveAsync(new AwayStretch { From = Today, Until = Today.AddDays(6) });
        if (savedSheet)
            await sheets.SaveAsync(new SitterSheet { Layout = layout, Visits = VisitPattern.EveryDay });
        var page = Open<SitterSheetPage>();
        page.WaitForAssertion(() => Assert.Contains(Spot, page.Find(".sitter-paper").TextContent));
        return page;
    }

    private static Task Change(IRenderedComponent<SitterSheetPage> page, string id, object value) =>
        page.Find("#" + id).ChangeAsync(new ChangeEventArgs { Value = value });

    private static void WithoutPlaces(string output)
    {
        Assert.Contains(Note, output);
        Assert.Contains("Fern", output);
        Assert.DoesNotContain(Room, output, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain(Spot, output, StringComparison.OrdinalIgnoreCase);
    }

    [Theory]
    [InlineData(SheetLayout.Labels, false)]
    [InlineData(SheetLayout.Labels, true)]
    [InlineData(SheetLayout.Visits, false)]
    [InlineData(SheetLayout.Visits, true)]
    [InlineData(SheetLayout.Chart, false)]
    [InlineData(SheetLayout.Chart, true)]
    public async Task The_checkbox_protects_print_and_share_before_storage_answers(SheetLayout layout, bool holdWrite)
    {
        var page = await OpenAsync(layout);
        var hold = store.HoldNext(holdWrite);
        var change = Change(page, "show-places", false);
        try
        {
            await hold.Entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            Assert.False((await sheets.GetAsync(SitterSheet.SheetId))!.HidePlaces);
            Button(page, "Share as text").Click();
            var sent = Assert.IsType<string>(Assert.Single(actions.Invocations["shareText"]).Arguments[0]);
            WithoutPlaces(sent);
            Button(page, "Print or save as PDF").Click();
            Assert.Single(actions.Invocations["print"]);
            // This is also the article printed by the browser's own Print command (without touching the app button).
            WithoutPlaces(page.Find(".sitter-paper").OuterHtml);
            Assert.Contains(Spot, page.Find(".sitter-list").TextContent);
        }
        finally
        {
            hold.Release.SetResult();
            await change;
        }
        Assert.True((await sheets.GetAsync(SitterSheet.SheetId))!.HidePlaces);
        await Change(page, "show-places", true);
        Assert.Contains(Spot, page.Find(".sitter-paper").TextContent);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task The_last_click_and_the_other_edits_survive_a_slow_first_choice(bool alreadySaved)
    {
        var page = await OpenAsync(SheetLayout.Labels, alreadySaved);
        var hold = store.HoldNext(write: true);
        var tasks = new List<Task> { Change(page, "show-places", false) };
        try
        {
            await hold.Entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            tasks.Add(Change(page, "show-places", true));
            tasks.Add(Change(page, "has-meter", true));
            tasks.Add(Change(page, "general-note", "Use the blue jug"));
            tasks.Add(Change(page, "show-places", false));
            tasks.Add(Change(page, "general-note", "Use the green jug"));
            page.WaitForAssertion(() => WithoutPlaces(page.Find(".sitter-paper").OuterHtml));
        }
        finally
        {
            hold.Release.SetResult();
            await Task.WhenAll(tasks);
        }
        var saved = await sheets.GetAsync(SitterSheet.SheetId);
        Assert.True(saved!.HidePlaces);
        Assert.True(saved.HasMeter);
        Assert.Equal("Use the green jug", saved.GeneralNote);
        WithoutPlaces(page.Find(".sitter-paper").OuterHtml);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task The_latest_note_is_shared_after_a_slow_first_note_and_a_privacy_choice(bool alreadySaved)
    {
        var page = await OpenAsync(SheetLayout.Chart, alreadySaved);
        var hold = store.HoldNext(write: true);
        var tasks = new List<Task> { Change(page, "general-note", "Use the blue jug") };
        try
        {
            await hold.Entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            if (!alreadySaved)
                Assert.Null(await sheets.GetAsync(SitterSheet.SheetId));
            tasks.Add(Change(page, "show-places", false));
            tasks.Add(Change(page, "has-meter", true));
            tasks.Add(Change(page, "general-note", "Use the green jug"));
            Button(page, "Share as text").Click();
            WithoutPlaces(Assert.IsType<string>(Assert.Single(actions.Invocations["shareText"]).Arguments[0]));
        }
        finally
        {
            hold.Release.SetResult();
            await Task.WhenAll(tasks);
        }
        var saved = await sheets.GetAsync(SitterSheet.SheetId);
        Assert.Empty(page.FindAll(".newer-version"));
        Assert.True(saved!.HidePlaces);
        Assert.True(saved.HasMeter);
        Assert.Equal("Use the green jug", saved.GeneralNote);
        Button(page, "Share as text").Click();
        Button(page, "Print or save as PDF").Click();
        Assert.Single(actions.Invocations["print"]);
        foreach (var output in new[] { page.Find(".sitter-paper").TextContent,
            Assert.IsType<string>(actions.Invocations["shareText"].Last().Arguments[0]) })
        {
            WithoutPlaces(output);
            Assert.Contains("Use the green jug", output);
            Assert.DoesNotContain("Use the blue jug", output);
        }
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task An_earlier_first_write_from_another_tab_is_not_overwritten(bool typing)
    {
        var page = await OpenAsync(SheetLayout.Labels, savedSheet: false);
        var hold = store.HoldNext(write: true);
        var change = typing ? Change(page, "general-note", "Use the blue jug") : Change(page, "show-places", false);
        try
        {
            await hold.Entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            Assert.Null(await sheets.GetAsync(SitterSheet.SheetId));
            await sheets.SaveAsync(new SitterSheet { GeneralNote = "Use the silver jug", HasMeter = true });
        }
        finally
        {
            hold.Release.SetResult();
            await change;
        }
        var saved = await sheets.GetAsync(SitterSheet.SheetId);
        Assert.Equal("Use the silver jug", saved!.GeneralNote);
        Assert.True(saved.HasMeter);
        if (typing)
        {
            Assert.Single(page.FindAll(".newer-version"));
            Assert.Equal("Use the blue jug", page.Find("#general-note").GetAttribute("value"));
            page.Find(".newer-version input[value=newer]").Change("newer");
            Button(page, "Save").Click();
            page.WaitForAssertion(() => Assert.Empty(page.FindAll(".newer-version")));
        }
        else
        {
            Assert.True(saved.HidePlaces);
            WithoutPlaces(page.Find(".sitter-paper").TextContent);
        }
        Assert.Contains("Use the silver jug", page.Find(".sitter-paper").TextContent);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task Failed_persistence_keeps_the_paper_private_and_offers_to_save_the_choice_again(bool alreadySaved)
    {
        var page = await OpenAsync(SheetLayout.Visits, alreadySaved);
        Stored.FailNextWriteOf(RecordKinds.SitterSheets);
        await Change(page, "show-places", false);
        WithoutPlaces(page.Find(".sitter-paper").OuterHtml);
        Button(page, "Share as text").Click();
        WithoutPlaces(Assert.IsType<string>(Assert.Single(actions.Invocations["shareText"]).Arguments[0]));
        var saved = await sheets.GetAsync(SitterSheet.SheetId);
        if (alreadySaved)
            Assert.False(saved!.HidePlaces);
        else
            Assert.Null(saved);
        page.Find(".sitter-options [role=alert] button").Click();
        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".sitter-options [role=alert]")));
        Assert.True((await sheets.GetAsync(SitterSheet.SheetId))!.HidePlaces);
        WithoutPlaces(page.Find(".sitter-paper").OuterHtml);
    }

    private sealed class Hold(bool write)
    {
        public bool Write { get; } = write;
        public TaskCompletionSource Entered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource Release { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
    }

    // Delay the actual get/put call from the real repository, including an insert-only first write.
    private sealed class HeldStore(StoredRecords inner) : IJSRuntime, IJSObjectReference
    {
        private Hold? next;
        public Hold HoldNext(bool write) => next = new Hold(write);

        public async ValueTask<T> InvokeAsync<T>(string identifier, object?[]? args)
        {
            if (identifier == "import")
                return (T)(object)this;
            if (next is { } hold && identifier is "put" or "get" && hold.Write == (identifier == "put")
                && args is [string name, ..] && name == RecordKinds.SitterSheets.Name)
            {
                next = null;
                hold.Entered.SetResult();
                await hold.Release.Task;
            }
            return await inner.InvokeAsync<T>(identifier, args);
        }

        public ValueTask<T> InvokeAsync<T>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
            InvokeAsync<T>(identifier, args);

        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}
