using System.Collections;
using System.IO.Compression;
using System.Reflection;
using System.Text;
using System.Text.Json;
using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.JSInterop;
using Stikling.Core.Flowering;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Sync;
using Stikling.Core.Wishlist;
using Stikling.Core.Settings;
using Stikling.Web.Components;
using Stikling.Web.Pages;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>
/// The records held in memory between reads: nothing a page does to a record it was given reaches them, and
/// they are dropped by everything that can change what is stored.
/// </summary>
public class ReadCacheTests
{
    private readonly Records browser = new();
    private readonly IndexedDbReadCache cache;
    private readonly IndexedDb db;

    public ReadCacheTests()
    {
        cache = new IndexedDbReadCache(browser);
        db = new IndexedDb(browser, null, cache);
    }

    private static Plant Monstera() => new() { Nickname = "Monstera", Tags = ["big"], ExtensionData = null };

    [Fact]
    public async Task A_store_is_only_read_once_until_something_changes()
    {
        browser.Store(RecordKinds.Plants, Monstera());
        await cache.StartAsync();

        Assert.Equal("Monstera", Assert.Single(await db.GetAllAsync(RecordKinds.Plants)).Nickname);
        Assert.Equal("Monstera", Assert.Single(await db.GetAllAsync(RecordKinds.Plants)).Nickname);

        Assert.Equal(1, browser.Reads);
    }

    [Fact]
    public async Task Two_reads_at_once_share_one_read_and_get_records_of_their_own()
    {
        browser.Store(RecordKinds.Plants, Monstera());
        await cache.StartAsync();
        browser.HoldReads = new TaskCompletionSource();

        var first = db.GetAllAsync(RecordKinds.Plants);
        var second = db.GetAllAsync(RecordKinds.Plants);
        browser.HoldReads.SetResult();

        Assert.NotSame((await first)[0], (await second)[0]);
        Assert.Equal(1, browser.Reads);
    }

    [Fact]
    public async Task Changing_a_plant_that_was_read_does_not_change_the_next_read()
    {
        var stored = Monstera();
        stored.GoodMonths = new() { ["prune"] = [3, 4] };
        browser.Store(RecordKinds.Plants, stored);
        await cache.StartAsync();

        var list = await db.GetAllAsync(RecordKinds.Plants);
        var plant = list[0];
        plant.Nickname = "Changed";
        plant.Tags.Add("typed but not saved");
        plant.GoodMonths!["prune"].Add(5);
        plant.OwnFields[Guid.NewGuid()] = "typed";
        list.Clear();

        var again = Assert.Single(await db.GetAllAsync(RecordKinds.Plants));
        Assert.Equal("Monstera", again.Nickname);
        Assert.Equal(["big"], again.Tags);
        Assert.Equal([3, 4], again.GoodMonths!["prune"]);
        Assert.Empty(again.OwnFields);
        Assert.Equal(1, browser.Reads);
    }

    [Fact]
    public async Task Changing_a_care_log_that_was_read_does_not_change_the_next_read()
    {
        browser.Store(RecordKinds.CareLogs, new CareLog
        {
            PlantId = Guid.NewGuid(), Kind = CareKind.Fertilised, Notes = "As logged",
            Products = [new ProductDose { Name = "Feed" }]
        });
        await cache.StartAsync();

        var log = Assert.Single(await db.GetAllAsync(RecordKinds.CareLogs));
        log.Notes = "Changed";
        log.Products[0].Name = "Changed";
        log.Products.Clear();

        var again = Assert.Single(await db.GetAllAsync(RecordKinds.CareLogs));
        Assert.Equal("As logged", again.Notes);
        Assert.Equal("Feed", Assert.Single(again.Products).Name);
        Assert.Equal(1, browser.Reads);
    }

    [Fact]
    public async Task Fields_a_newer_version_added_are_in_every_copy()
    {
        browser.Raw(RecordKinds.Plants, $$"""{"id":"{{Guid.NewGuid()}}","nickname":"Monstera","fromTheFuture":{"a":[1,2]} }""");
        await cache.StartAsync();

        (await db.GetAllAsync(RecordKinds.Plants))[0].ExtensionData!.Clear();

        var again = Assert.Single(await db.GetAllAsync(RecordKinds.Plants));
        Assert.Equal("""{"a":[1,2]}""", again.ExtensionData!["fromTheFuture"].GetRawText());
    }

    public static TheoryData<string> Kinds => [.. RecordKinds.All.Select(k => k.Name)];

    /// <summary>
    /// Every kind of record, with something in every field: the copy holds the same, and shares nothing that can
    /// be changed. A new field of a type the copier doesn't know fails here, and its store wouldn't be held.
    /// </summary>
    [Theory]
    [MemberData(nameof(Kinds))]
    public void A_copy_of_any_kind_of_record_is_equal_and_shares_nothing_that_can_change(string kind)
    {
        var type = RecordKinds.All.Single(k => k.Name == kind).GetType();
        while (!type.IsGenericType)
            type = type.BaseType!;
        type = type.GetGenericArguments()[0];

        var copier = RecordCopier.For(type);
        Assert.NotNull(copier);
        var original = Filled(type, 0)!;

        var copy = copier(original);

        Assert.Equal(JsonSerializer.Serialize(original, type), JsonSerializer.Serialize(copy, type));
        var mine = Changeable(original);
        Assert.NotEmpty(mine);
        Assert.Empty(Changeable(copy).Intersect(mine, ReferenceEqualityComparer.Instance));
    }

    [Fact]
    public async Task Every_way_of_writing_drops_the_store_at_once()
    {
        var plant = Monstera();
        browser.Store(RecordKinds.Plants, plant);
        await cache.StartAsync();

        Func<Task>[] writes =
        [
            () => db.PutAsync(RecordKinds.Plants, plant),
            () => db.PutManyAsync(RecordKinds.Plants, [plant])
        ];
        foreach (var write in writes)
        {
            await db.GetAllAsync(RecordKinds.Plants);
            var before = browser.Reads;
            await write();
            await db.GetAllAsync(RecordKinds.Plants);
            Assert.Equal(before + 1, browser.Reads);
        }
    }

    [Theory]
    [InlineData(true, false)]
    [InlineData(false, true)]
    [InlineData(false, false)]
    public async Task An_insert_drops_the_store_even_when_refused_or_interrupted(bool refused, bool interrupted)
    {
        var sellers = new IndexedDbSellerRepository(db, TimeProvider.System);
        await cache.StartAsync();
        await db.GetAllAsync(RecordKinds.Sellers);
        var before = browser.Reads;
        browser.TurnDownWrites = refused;
        browser.FailWrites = interrupted;
        var seller = new Seller { Name = "Shop" };

        if (interrupted)
            await Assert.ThrowsAsync<JSException>(() => sellers.AddAdoptedAsync(seller));
        else
            Assert.Equal(!refused, await sellers.AddAdoptedAsync(seller));

        await db.GetAllAsync(RecordKinds.Sellers);
        Assert.Equal(before + 1, browser.Reads);
        Assert.Equal(!refused && !interrupted, browser.Told.Contains(RecordKinds.Sellers.Name));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_write_over_a_version_drops_the_store_whether_or_not_it_is_turned_down(bool turnedDown)
    {
        var plant = Monstera();
        browser.Store(RecordKinds.Plants, plant);
        await cache.StartAsync();
        await db.GetAllAsync(RecordKinds.Plants);
        var before = browser.Reads;

        browser.TurnDownWrites = turnedDown;
        plant.WritesOver = plant.UpdatedAt;
        var error = await Record.ExceptionAsync(() => db.PutAsync(RecordKinds.Plants, plant));

        Assert.Equal(turnedDown, error is RecordChangedException);
        await db.GetAllAsync(RecordKinds.Plants);
        Assert.Equal(before + 1, browser.Reads);
    }

    [Fact]
    public async Task A_saved_change_is_in_the_next_read_and_other_stores_stay()
    {
        var plant = Monstera();
        browser.Store(RecordKinds.Plants, plant);
        browser.Store(RecordKinds.CareLogs, new CareLog());
        await cache.StartAsync();
        await db.GetAllAsync(RecordKinds.CareLogs);
        var mine = Assert.Single(await db.GetAllAsync(RecordKinds.Plants));

        mine.Nickname = "Renamed";
        await db.PutAsync(RecordKinds.Plants, mine);

        Assert.Equal("Renamed", Assert.Single(await db.GetAllAsync(RecordKinds.Plants)).Nickname);
        var reads = browser.Reads;
        await db.GetAllAsync(RecordKinds.CareLogs);
        Assert.Equal(reads, browser.Reads);
    }

    [Fact]
    public async Task The_store_is_already_dropped_when_a_listener_hears_of_the_write()
    {
        var plant = Monstera();
        browser.Store(RecordKinds.Plants, plant);
        await cache.StartAsync();
        await db.GetAllAsync(RecordKinds.Plants);
        Task<List<Plant>>? heard = null;
        db.StoreChanged += _ => heard = db.GetAllAsync(RecordKinds.Plants);

        plant.Nickname = "Renamed";
        await db.PutAsync(RecordKinds.Plants, plant);

        Assert.Equal("Renamed", Assert.Single(await heard!).Nickname);
    }

    [Fact]
    public async Task A_read_that_began_before_a_write_is_not_kept()
    {
        var plant = Monstera();
        browser.Store(RecordKinds.Plants, plant);
        await cache.StartAsync();
        browser.HoldReads = new TaskCompletionSource();
        var early = db.GetAllAsync(RecordKinds.Plants);

        var renamed = Monstera();
        renamed.Id = plant.Id;
        renamed.Nickname = "Renamed";
        await db.PutAsync(RecordKinds.Plants, renamed);
        browser.HoldReads.SetResult();
        browser.HoldReads = null;

        Assert.Equal("Monstera", Assert.Single(await early).Nickname);
        Assert.Equal("Renamed", Assert.Single(await db.GetAllAsync(RecordKinds.Plants)).Nickname);
    }

    [Fact]
    public async Task A_read_that_failed_is_tried_again()
    {
        browser.Store(RecordKinds.Plants, Monstera());
        await cache.StartAsync();
        browser.FailReads = true;
        await Assert.ThrowsAsync<JSException>(() => db.GetAllAsync(RecordKinds.Plants));

        browser.FailReads = false;
        Assert.Single(await db.GetAllAsync(RecordKinds.Plants));
    }

    [Fact]
    public async Task Records_from_the_server_drop_their_store_before_the_sync_is_done()
    {
        var plant = Monstera();
        browser.Store(RecordKinds.Plants, plant);
        var store = new IndexedDbSyncStore(browser);
        await ListenAsync(store: store);
        await db.GetAllAsync(RecordKinds.Plants);

        plant.Nickname = "From the server";
        await store.SaveFromServerAsync(RecordKinds.Plants.Name, [new ServerCopy(Records.Json(plant), null)]);

        Assert.Equal("From the server", Assert.Single(await db.GetAllAsync(RecordKinds.Plants)).Nickname);
    }

    [Fact]
    public async Task Removing_everything_from_the_device_drops_everything()
    {
        browser.Store(RecordKinds.Plants, Monstera());
        var store = new IndexedDbSyncStore(browser);
        await ListenAsync(store: store);
        await db.GetAllAsync(RecordKinds.Plants);

        await store.RemoveCopyAsync(new DeviceCopy(null));

        Assert.Empty(await db.GetAllAsync(RecordKinds.Plants));
        Assert.Equal([null], browser.ToldRemoved);
    }

    [Fact]
    public async Task Removing_a_copy_that_is_not_open_here_is_told_to_the_tabs_that_have_it_open()
    {
        var store = new IndexedDbSyncStore(browser);
        await ListenAsync(store: store);
        var id = Guid.NewGuid();

        await store.RemoveCopyAsync(new DeviceCopy(id));

        Assert.Equal([id.ToString("D")], browser.ToldRemoved);
    }

    [Fact]
    public async Task A_copy_removed_in_another_tab_is_dropped_before_the_pages_read_again()
    {
        browser.Store(RecordKinds.Plants, Monstera());
        var sync = Sync();
        await ListenAsync(sync: sync);
        await db.GetAllAsync(RecordKinds.Plants);
        Task<List<Plant>>? page = null;
        sync.Received += () => page = db.GetAllAsync(RecordKinds.Plants);
        browser.Store(RecordKinds.Plants, Array.Empty<Plant>());

        cache.OnRemovedElsewhere();

        Assert.Empty(await page!);
    }

    [Fact]
    public async Task What_a_sync_received_drops_everything_before_the_pages_hear()
    {
        browser.Store(RecordKinds.Plants, Monstera());
        var sync = Sync();
        await ListenAsync(sync: sync);
        await db.GetAllAsync(RecordKinds.Plants);
        Task<List<Plant>>? page = null;
        sync.Received += () => page = db.GetAllAsync(RecordKinds.Plants);
        browser.Store(RecordKinds.Plants, new Plant { Nickname = "Ficus" });

        sync.NotifyChanged();

        Assert.Equal("Ficus", Assert.Single(await page!).Nickname);
    }

    [Fact]
    public async Task A_restored_backup_drops_everything_before_the_pages_hear()
    {
        browser.Store(RecordKinds.Plants, Monstera());
        var sync = Sync();
        var backup = new BackupService(db, null!, null!, sync, null!, null!,
            new CollectionsService(new DeviceFiles(browser), null!, null!, null!, null!, browser), TimeProvider.System);
        await ListenAsync(sync: sync, backup: backup);
        await db.GetAllAsync(RecordKinds.Plants);
        Task<List<Plant>>? page = null;
        backup.Restored += () => page = db.GetAllAsync(RecordKinds.Plants);
        using var zip = new MemoryStream();
        using (var archive = new ZipArchive(zip, ZipArchiveMode.Create, leaveOpen: true))
        using (var entry = archive.CreateEntry("data.json").Open())
            entry.Write(Encoding.UTF8.GetBytes($$"""{"app":"Stikling","version":1,"plants":[{"id":"{{Guid.NewGuid()}}","nickname":"Restored","updatedAt":"2026-01-01T00:00:00Z"}]}"""));
        zip.Position = 0;

        await backup.ImportAsync(zip, saveFirst: false);

        Assert.Equal(["Monstera", "Restored"], (await page!).Select(p => p.Nickname).Order());
    }

    public static TheoryData<string> WaysToSwitch => ["another collection", "a copy to look at", "the main one", "the main one without a reload"];

    [Theory]
    [MemberData(nameof(WaysToSwitch))]
    public async Task Switching_collection_drops_everything_and_nothing_more_is_held(string way)
    {
        browser.Store(RecordKinds.Plants, Monstera());
        var collections = new CollectionsService(new DeviceFiles(browser), null!, null!, new IndexedDbSyncStore(browser), new Address(), browser);
        await ListenAsync(collections: collections);
        await db.GetAllAsync(RecordKinds.Plants);
        browser.Store(RecordKinds.Plants, new Plant { Nickname = "In the other collection" });

        await (way switch
        {
            "another collection" => collections.SwitchToAsync(Guid.NewGuid()),
            "a copy to look at" => collections.OpenCopyAsync(new DeviceCopy(Guid.NewGuid())),
            "the main one" => collections.OpenMainAsync(),
            _ => collections.UseMainAsync(),
        });

        Assert.Equal("In the other collection", Assert.Single(await db.GetAllAsync(RecordKinds.Plants)).Nickname);
        var reads = browser.Reads;
        await db.GetAllAsync(RecordKinds.Plants);
        Assert.Equal(reads + 1, browser.Reads);
    }

    [Fact]
    public async Task A_write_is_told_to_the_other_tabs_and_theirs_drop_the_store_here()
    {
        browser.Store(RecordKinds.Plants, Monstera());
        await cache.StartAsync();

        await db.PutAsync(RecordKinds.Plants, Monstera());
        Assert.Equal(["plants"], browser.Told);

        await db.GetAllAsync(RecordKinds.Plants);
        var reads = browser.Reads;
        cache.OnChangedElsewhere("careLogs");
        await db.GetAllAsync(RecordKinds.Plants);
        Assert.Equal(reads, browser.Reads);
        cache.OnChangedElsewhere("plants");
        await db.GetAllAsync(RecordKinds.Plants);
        cache.OnChangedElsewhere(null);
        await db.GetAllAsync(RecordKinds.Plants);
        Assert.Equal(reads + 2, browser.Reads);
        // Hearing of a write isn't one, or two tabs would go on telling each other
        Assert.Single(browser.Told);
    }

    [Fact]
    public async Task Nothing_is_held_where_other_tabs_cannot_be_heard()
    {
        browser.CanHearTabs = false;
        browser.Store(RecordKinds.Plants, Monstera());
        await cache.StartAsync();

        await db.GetAllAsync(RecordKinds.Plants);
        await db.GetAllAsync(RecordKinds.Plants);

        Assert.Equal(2, browser.Reads);
    }

    private async Task ListenAsync(IndexedDbSyncStore? store = null, SyncRunner? sync = null, BackupService? backup = null, CollectionsService? collections = null)
    {
        sync ??= Sync();
        cache.Listen(store ?? new IndexedDbSyncStore(browser), sync,
            backup ?? new BackupService(db, null!, null!, sync, null!, null!, null!, TimeProvider.System),
            collections ?? new CollectionsService(null!, null!, null!, null!, null!, browser));
        await cache.StartAsync();
    }

    private SyncRunner Sync() => new(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!,
        null!, null!, null!, null!, null!, new Stikling.Core.Sync.Adoption([], (_, _) => { }), browser, TimeProvider.System);

    // An object of the type with something in every field, two of each in lists
    private static object? Filled(Type type, int depth)
    {
        type = Nullable.GetUnderlyingType(type) ?? type;
        if (type == typeof(string)) return "text";
        if (type == typeof(bool)) return true;
        if (type == typeof(Guid)) return Guid.NewGuid();
        if (type == typeof(DateOnly)) return new DateOnly(2026, 5, 4);
        if (type == typeof(TimeOnly)) return new TimeOnly(9, 30);
        if (type == typeof(DateTimeOffset)) return new DateTimeOffset(2026, 5, 4, 9, 30, 0, TimeSpan.Zero);
        if (type == typeof(JsonElement)) return JsonDocument.Parse("""{"a":[1]}""").RootElement.Clone();
        if (type.IsEnum) return Enum.GetValues(type).GetValue(Enum.GetValues(type).Length - 1);
        if (type.IsPrimitive || type == typeof(decimal)) return Convert.ChangeType(3, type);
        if (type.IsGenericType && type.GetGenericTypeDefinition() == typeof(List<>))
        {
            var list = (IList)Activator.CreateInstance(type)!;
            list.Add(Filled(type.GetGenericArguments()[0], depth + 1));
            list.Add(Filled(type.GetGenericArguments()[0], depth + 1));
            return list;
        }
        if (type.IsGenericType && type.GetGenericTypeDefinition() == typeof(Dictionary<,>))
        {
            var map = (IDictionary)Activator.CreateInstance(type)!;
            map.Add(Filled(type.GetGenericArguments()[0], depth + 1)!, Filled(type.GetGenericArguments()[1], depth + 1));
            return map;
        }

        Assert.True(depth < 8, $"{type} is too deep");
        var made = System.Runtime.CompilerServices.RuntimeHelpers.GetUninitializedObject(type);
        foreach (var field in FieldsOf(type))
            field.SetValue(made, Filled(field.FieldType, depth + 1));
        return made;
    }

    // Every object in there that could be changed by someone holding it
    private static HashSet<object> Changeable(object root)
    {
        var found = new HashSet<object>(ReferenceEqualityComparer.Instance);
        void Visit(object? value)
        {
            if (value is null or string or JsonElement || value.GetType() is { IsPrimitive: true } or { IsEnum: true })
                return;
            var type = value.GetType();
            if (!type.IsValueType && !found.Add(value))
                return;
            if (value is IDictionary map)
                foreach (var item in map.Values) Visit(item);
            else if (value is IEnumerable items)
                foreach (var item in items) Visit(item);
            else if (type.Assembly == typeof(Entity).Assembly)
                foreach (var field in FieldsOf(type)) Visit(field.GetValue(value));
        }
        Visit(root);
        return found;
    }

    private static IEnumerable<FieldInfo> FieldsOf(Type type)
    {
        for (var t = type; t is not null && t != typeof(object); t = t.BaseType)
            foreach (var field in t.GetFields(BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.DeclaredOnly))
                yield return field;
    }

    private sealed class Address : NavigationManager
    {
        public Address() => Initialize("https://localhost/", "https://localhost/");

        protected override void NavigateToCore(string uri, NavigationOptions options) { }
    }

    /// <summary>The database, with what is written in it read back, and the module that tells the other tabs.</summary>
    private sealed class Records : IJSRuntime, IJSObjectReference
    {
        private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
        private readonly Dictionary<string, Dictionary<Guid, string>> stores = [];

        public int Reads { get; private set; }
        public List<string?> Told { get; } = [];
        public List<string?> ToldRemoved { get; } = [];
        public bool CanHearTabs { get; set; } = true;
        public bool FailReads { get; set; }
        public bool FailWrites { get; set; }
        public bool TurnDownWrites { get; set; }
        public TaskCompletionSource? HoldReads { get; set; }

        public static JsonElement Json<T>(T record) => JsonSerializer.SerializeToElement(record, Web);

        public void Store<T>(RecordKind<T> kind, params T[] records) where T : Entity =>
            stores[kind.Name] = records.ToDictionary(r => r.Id, r => JsonSerializer.Serialize(r, Web));

        public void Raw<T>(RecordKind<T> kind, string json) where T : Entity =>
            stores[kind.Name] = new() { [JsonDocument.Parse(json).RootElement.GetProperty("id").GetGuid()] = json };

        private Dictionary<Guid, string> Of(object? store) =>
            stores.TryGetValue((string)store!, out var found) ? found : stores[(string)store!] = [];

        private void Put(object? store, JsonElement record) => Of(store)[record.GetProperty("id").GetGuid()] = record.GetRawText();

        public async ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args)
        {
            switch (identifier)
            {
                case "import" or "restoreSnapshot":
                    return (TValue)(object)this;
                case "watch":
                    return typeof(TValue) == typeof(bool) ? (TValue)(object)CanHearTabs : default!;
                case "changed":
                    Told.Add((string?)args![0]);
                    return default!;
                case "getAll":
                    Reads++;
                    if (FailReads)
                        throw new JSException("The database is closing");
                    var all = $"[{string.Join(",", Of(args![0]).Values)}]";
                    if (HoldReads is { } hold)
                        await hold.Task;
                    return JsonSerializer.Deserialize<TValue>(all, Web)!;
                case "put" when FailWrites:
                    throw new JSException("The database is closing");
                case "put" when TurnDownWrites:
                    return (TValue)(object)false;
                case "put":
                    Put(args![0], JsonSerializer.SerializeToElement(args[1], Web));
                    return typeof(TValue) == typeof(bool) ? (TValue)(object)true : default!;
                case "commitRestore":
                    foreach (var (store, rows) in (IReadOnlyDictionary<string, List<JsonElement>>)args![0]!)
                        foreach (var row in rows)
                            Put(store, row);
                    return default!;
                case "putMany":
                    foreach (var record in JsonSerializer.SerializeToElement(args![1], Web).EnumerateArray())
                        Put(args[0], record);
                    return default!;
                case "saveFromServer":
                    foreach (var copy in (IReadOnlyList<ServerCopy>)args![1]!)
                        Put(args[0], copy.Data);
                    return default!;
                case "removeCopy":
                    stores.Clear();
                    return (TValue)(object)true;
                case "removed":
                    ToldRemoved.Add((string?)args![0]);
                    return default!;
                default:
                    return default!;
            }
        }

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
            InvokeAsync<TValue>(identifier, args);

        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}

/// <summary>The pages that read the same store many times, or drew a whole long list again for one change in it.</summary>
public class ReadCacheAndPagesPerfTests : PlantPageTestSupport
{
    private readonly NameFiles nameFiles = new();

    public ReadCacheAndPagesPerfTests()
    {
        JSInterop.SetupModule("./js/files.js").Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/photogrid.js").Mode = JSRuntimeMode.Loose;
    }

    [Fact]
    public async Task Ticking_one_plant_draws_only_that_card()
    {
        var one = await AddPlantAsync("One");
        var two = await AddPlantAsync("Two");
        var selected = new HashSet<Guid>();
        var cut = Render<PlantCards>(p => p.Add(c => c.Plants, [one, two]).Add(c => c.Selected, selected));
        var cards = cut.FindComponents<PlantCard>();
        var tiles = cut.FindComponents<PlantTile>();
        int[] Counts() => [cards[0].RenderCount, cards[1].RenderCount, tiles[0].RenderCount, tiles[1].RenderCount];
        var before = Counts();

        selected.Add(two.Id);
        cut.Render();

        Assert.Equal([before[0], before[1] + 1, before[2], before[3] + 1], Counts());
        Assert.False(cards[0].Find("input").HasAttribute("checked"));
        Assert.True(cards[1].Find("input").HasAttribute("checked"));
        Assert.True(tiles[1].Find("input").HasAttribute("checked"));
    }

    [Fact]
    public async Task A_card_shows_a_plant_that_was_saved_or_read_again()
    {
        var plant = await AddPlantAsync("One");
        var cut = Render<PlantCards>(p => p.Add(c => c.Plants, [plant]).Add(c => c.Selected, []));

        plant.Nickname = "Renamed";
        plant.TouchUpdatedAt(plant.UpdatedAt.AddMinutes(1));
        cut.Render();
        Assert.All(cut.FindAll(".item-name-text"), name => Assert.Equal("Renamed", name.TextContent));

        cut.Render(p => p.Add(c => c.Plants, [new Plant { Id = plant.Id, Nickname = "Read again", UpdatedAt = plant.UpdatedAt }]));
        Assert.All(cut.FindAll(".item-name-text"), name => Assert.Equal("Read again", name.TextContent));
    }

    [Fact]
    public async Task Searching_the_plants_keeps_the_cards_that_still_match()
    {
        AddPlantsPage();
        var ficus = await AddPlantAsync("Ficus");
        await AddPlantAsync("Aloe");
        var cut = PlantsPage();
        cut.WaitForAssertion(() => Assert.Equal(2, cut.FindComponents<PlantCard>().Count));
        var card = cut.FindComponents<PlantCard>().Single(c => c.Instance.Plant.Id == ficus.Id).Instance;

        cut.Find("input[type=search]").Input("fic");

        Assert.Same(card, Assert.Single(cut.FindComponents<PlantCard>()).Instance);
    }

    [Fact]
    public async Task The_plants_page_only_loads_the_big_list_of_names_for_a_search_with_wishes()
    {
        AddPlantsPage(new Wish { Name = "Hoya" });
        await AddPlantAsync("Ficus");
        nameFiles.Hold = new TaskCompletionSource();

        var cut = PlantsPage();
        cut.WaitForAssertion(() => Assert.Single(cut.FindComponents<PlantCard>()));
        Assert.Equal(0, nameFiles.Loads);

        cut.Find("input[type=search]").Input("hoy");
        Assert.Equal(1, nameFiles.Loads);
        // Found by its own name while the list is still on its way
        Assert.Contains("Hoya", cut.Markup);
        // The list arriving draws the page again, which replaces the search box's handler
        var renders = cut.RenderCount;
        nameFiles.Hold.SetResult();
        cut.WaitForState(() => cut.RenderCount > renders);
        cut.Find("input[type=search]").Input("hoya");
        Assert.Contains("Hoya", cut.Markup);
    }

    [Fact]
    public async Task The_table_has_its_rows_when_it_is_opened_and_after_a_search()
    {
        AddPlantsPage();
        await AddPlantAsync("Ficus");
        await AddPlantAsync("Aloe");
        var cut = PlantsPage();
        cut.WaitForAssertion(() => Assert.Equal(2, cut.FindComponents<PlantCard>().Count));

        await cut.Find("button[title='Table view']").ClickAsync(new());
        Assert.Equal(["Aloe", "Ficus"], cut.FindComponent<Stikling.Web.Components.PlantTable>().Instance.Rows.Select(r => r.Plant.Nickname));

        cut.Find("input[type=search]").Input("fic");
        Assert.Equal(["Ficus"], cut.FindComponent<Stikling.Web.Components.PlantTable>().Instance.Rows.Select(r => r.Plant.Nickname));
    }

    [Fact]
    public async Task The_results_read_the_history_once_however_many_propagations_failed()
    {
        Services.AddSingleton(EmptyRepository.Of<IPropagationCareLogRepository>());
        var propagations = (InMemoryPropagations)Services.GetRequiredService<IPropagationRepository>();
        for (var i = 0; i < 5; i++)
            await propagations.SaveAsync(new Propagation { Genus = "Hoya", InitialCount = 3, FailedCount = 1, StartedOn = Today.AddDays(-30) });
        var before = TimelineStore.Reads;

        var cut = Render<PropagationStats>();

        cut.WaitForAssertion(() => Assert.NotEmpty(cut.FindAll(".results-section")));
        Assert.Equal(before + 1, TimelineStore.Reads);
    }

    [Fact]
    public async Task All_photos_draws_the_months_in_rows_as_wide_as_the_screen_fits()
    {
        var plant = await AddPlantAsync("Monstera");
        for (var i = 0; i < 7; i++)
            await PhotoStore.AddAsync(new Photo { SubjectType = SubjectType.Plant, SubjectId = plant.Id, TakenAt = Clock.GetUtcNow().AddMinutes(-i) });

        var cut = Render<AllPhotos>();

        cut.WaitForAssertion(() => Assert.Equal(7, cut.FindAll("[role=listitem] a").Count));
        Assert.Equal(3, cut.FindAll("[role=list] .all-photos-grid").Count);
        var inOrder = cut.FindAll("[role=listitem] a").Select(a => a.GetAttribute("href")).ToList();

        await cut.InvokeAsync(() => cut.Instance.SetGrid(5, 180));

        cut.WaitForAssertion(() => Assert.Equal(2, cut.FindAll("[role=list] .all-photos-grid").Count));
        Assert.Equal(inOrder, cut.FindAll("[role=listitem] a").Select(a => a.GetAttribute("href")));
        // The room is offered, since a plant in it has a photo
        Assert.Contains(cut.FindAll("option"), o => o.TextContent == "Living room");
    }

    [Fact]
    public async Task Many_changes_in_a_row_run_the_work_once()
    {
        var runs = 0;
        using var debounce = new Debounce(TimeSpan.FromMilliseconds(100), TimeProvider.System, () => { runs++; return Task.CompletedTask; });

        await Task.WhenAll(Enumerable.Range(0, 300).Select(_ => debounce.RunAsync()));
        Assert.Equal(1, runs);

        await debounce.RunAsync();
        Assert.Equal(2, runs);

        var last = debounce.RunAsync();
        debounce.Dispose();
        await last;
        Assert.Equal(2, runs);
    }

    private IRenderedComponent<Stikling.Web.Pages.Plants> PlantsPage() =>
        Render<Stikling.Web.Pages.Plants>(p => p.AddCascadingValue(Editor));

    private void AddPlantsPage(params Wish[] wishes)
    {
        Services.AddSingleton(new WishService(new Wishes(wishes), PhotoStore, Clock));
        Services.AddSingleton(new SavedViewService(EmptyRepository.Of<ISavedViewRepository>()));
        Services.AddSingleton(EmptyRepository.Of<IFloweringMarkRepository>());
        Services.AddSingleton(new Announcer());
        Services.AddSingleton(new SitterSheetActions(JSInterop.JSRuntime));
        Services.AddSingleton(new Stikling.Core.Names.PlantNameService(nameFiles, PlantStore, new InMemoryPropagations(),
            new SettingsService(EmptyRepository.Of<ISettingsRepository>()), new English()));
    }

    private sealed class Wishes : InMemoryRecords<Wish>, IWishRepository
    {
        public Wishes(IEnumerable<Wish> wishes)
        {
            foreach (var wish in wishes)
                Records[wish.Id] = wish;
        }
    }

    /// <summary>The big list of names, which can be held back, with how many times it was asked for.</summary>
    private sealed class NameFiles : Stikling.Core.Names.IPlantNameSource
    {
        public int Loads { get; private set; }
        public TaskCompletionSource? Hold { get; set; }

        public async Task<Stikling.Core.Names.PlantNameData> LoadAsync()
        {
            Loads++;
            if (Hold is { } hold)
                await hold.Task;
            return Stikling.Core.Names.PlantNameData.Empty;
        }

        public Task<Stikling.Core.Names.EverydayNameData> LoadEverydayAsync(string language) =>
            Task.FromResult(Stikling.Core.Names.EverydayNameData.Empty);
    }

    private sealed class English : Stikling.Core.Names.IDeviceLanguages
    {
        public Task<IReadOnlyList<string>> GetAsync() => Task.FromResult<IReadOnlyList<string>>(["en-GB"]);
    }

    /// <summary>A list of plants as cards and as tiles, all in select mode, drawn the way the Plants page does.</summary>
    private sealed class PlantCards : ComponentBase
    {
        [Parameter] public IReadOnlyList<Plant> Plants { get; set; } = [];
        [Parameter] public HashSet<Guid> Selected { get; set; } = [];

        protected override void BuildRenderTree(Microsoft.AspNetCore.Components.Rendering.RenderTreeBuilder builder)
        {
            foreach (var plant in Plants)
            {
                builder.OpenComponent<PlantCard>(0);
                builder.AddComponentParameter(1, nameof(PlantCard.Plant), plant);
                builder.AddComponentParameter(2, nameof(PlantCard.Selectable), true);
                builder.AddComponentParameter(3, nameof(PlantCard.Selected), Selected.Contains(plant.Id));
                builder.AddComponentParameter(4, nameof(PlantCard.Pests), new List<PestCase>());
                builder.CloseComponent();
                builder.OpenComponent<PlantTile>(5);
                builder.AddComponentParameter(6, nameof(PlantTile.Plant), plant);
                builder.AddComponentParameter(7, nameof(PlantTile.Selectable), true);
                builder.AddComponentParameter(8, nameof(PlantTile.Selected), Selected.Contains(plant.Id));
                builder.CloseComponent();
            }
        }
    }
}
