using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Microsoft.JSInterop;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;
using Stikling.Core;
using Stikling.Web.Components;
using Stikling.Web.Pages;
using Stikling.Web.Services;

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
    public async Task An_action_that_needs_all_the_records_stops_at_the_boundary()
    {
        await using var context = Context();
        var boundary = context.Render<RecordBoundary>(p => p.AddCascadingValue(Route<BackupAndStorage>())
            .Add(c => c.ChildContent, (RenderFragment)(builder =>
            {
                builder.OpenComponent<ExportButton>(0);
                builder.AddAttribute(1, nameof(ExportButton.Backup), Backup());
                builder.CloseComponent();
            })));

        boundary.Find("button").Click();
        boundary.WaitForAssertion(() => Assert.Contains("still saved", boundary.Find("[role=alert]").TextContent));
        Assert.Empty(boundary.FindAll("button"));
        Assert.DoesNotContain(browser.Calls, c => c is "download" or "write" or "share");
        Assert.Empty(browser.Written);
    }

    private sealed class ExportButton : ComponentBase
    {
        [Parameter] public BackupService Backup { get; set; } = default!;

        protected override void BuildRenderTree(Microsoft.AspNetCore.Components.Rendering.RenderTreeBuilder builder)
        {
            builder.OpenElement(0, "button");
            builder.AddAttribute(1, "onclick", EventCallback.Factory.Create(this, () => Backup.ExportAsync()));
            builder.CloseElement();
        }
    }

    [Fact]
    public async Task A_failed_page_is_replaced_by_a_read_only_list_and_a_sync_can_recover_it()
    {
        await using var context = Context();
        var boundary = context.Render<RecordBoundary>(p => p.AddCascadingValue(Route<Plants>())
            .Add(c => c.ChildContent, (RenderFragment)(builder =>
            {
                builder.OpenComponent<StrictList>(0);
                builder.CloseComponent();
            })));

        boundary.WaitForAssertion(() => Assert.Contains("Monstera", boundary.Find("a").TextContent));
        Assert.Empty(boundary.FindAll("input, button"));
        Assert.Single(log.Lines);
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Good}}","nickname":"Readable again"}""");
        await boundary.InvokeAsync(context.Services.GetRequiredService<SyncRunner>().NotifyChanged);
        boundary.WaitForAssertion(() => Assert.Contains("Readable again", boundary.Markup));
        Assert.Empty(boundary.FindAll("[role=alert]"));
        Assert.Empty(browser.Written);
    }

    private sealed class StrictList : ComponentBase
    {
        [Inject] public IPlantRepository Plants { get; set; } = default!;
        private string? name;

        protected override async Task OnInitializedAsync() =>
            name = (await Plants.GetAllAsync()).Single().Nickname;

        protected override void BuildRenderTree(Microsoft.AspNetCore.Components.Rendering.RenderTreeBuilder builder) =>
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
        await Assert.ThrowsAsync<InvalidOperationException>(() => display.DeleteAsync(RecordKinds.Plants.Name, plant.Id));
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
        page.WaitForAssertion(() => Assert.Contains("Monstera", page.Find("a").TextContent));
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
        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.DeleteAsync(RecordKinds.Plants.Name, new Guid(Bad)));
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
        var backup = Backup();

        await Assert.ThrowsAsync<UnreadableRecordException>(() => backup.ExportAsync());

        Assert.DoesNotContain(browser.Calls, c => c is "download" or "write" or "share");
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task A_bad_record_in_a_later_store_stops_restore_before_even_a_pot_is_written()
    {
        await Assert.ThrowsAsync<UnreadableRecordException>(() => Backup().ImportAsync(BackupFile()));
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task A_healthy_restore_reads_each_store_once_before_writing()
    {
        browser.Store(RecordKinds.Plants.Name);
        var summary = await Backup().ImportAsync(BackupFile());
        Assert.Equal(2, summary.Added);
        Assert.Equal(BackupData.RestoreOrder.Count, browser.Reads);
        Assert.True(browser.Calls.LastIndexOf("getAll") < browser.Calls.IndexOf("putMany"));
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

    private static SyncRunner Sync() => new(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!,
        null!, null!, null!, null!, null!, new Adoption([], (_, _) => { }), null!, TimeProvider.System);

    private BackupService Backup() =>
        new(db, null!, null!, Sync(), new DeviceFiles(browser), new BackupFolder(browser), null!, TimeProvider.System);

    private sealed class Logged : ILogger<IndexedDb>
    {
        public List<string> Lines { get; } = [];

        public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;

        public bool IsEnabled(LogLevel logLevel) => true;

        public void Log<TState>(LogLevel logLevel, EventId eventId, TState state, Exception? exception,
            Func<TState, Exception?, string> formatter) => Lines.Add(formatter(state, exception) + exception);
    }

    /// <summary>The browser with db.js: records are kept as JSON and read into their types as Blazor does it.</summary>
    private sealed class Browser : IJSRuntime, IJSObjectReference
    {
        private static readonly JsonSerializerOptions Web = new() { PropertyNamingPolicy = JsonNamingPolicy.CamelCase, PropertyNameCaseInsensitive = true };
        private readonly Dictionary<string, List<string>> stores = [];

        public List<string> Calls { get; } = [];
        public List<string> Written { get; } = [];
        public int Reads { get; private set; }

        /// <summary>The read of a whole store fails, though every record in it can be read.</summary>
        public bool GetAllFails { get; set; }

        public void Store(string store, params string[] records) => stores[store] = [.. records];

        private List<string> Stored(object? store) => stores.GetValueOrDefault((string)store!) ?? [];

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args)
        {
            Calls.Add(identifier);
            switch (identifier)
            {
                case "import":
                    return ValueTask.FromResult((TValue)(object)this);
                case "getAll":
                    Reads++;
                    if (GetAllFails)
                        return ValueTask.FromException<TValue>(new JSException("The database is closing"));
                    return Read<TValue>($"[{string.Join(",", Stored(args![0]))}]");
                // db.js takes a store and an id, unlike the other modules' gets
                case "get" when args!.Length == 2:
                    var id = args![1]!.ToString()!;
                    return Read<TValue>(Stored(args[0]).FirstOrDefault(r => r.Contains(id)) ?? "null");
                case "put" or "putMany" or "remove":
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
