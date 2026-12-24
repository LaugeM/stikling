using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Microsoft.Extensions.Logging;
using Microsoft.JSInterop;
using Microsoft.JSInterop.Infrastructure;
using Stikling.Core;
using Stikling.Core.Models;
using Stikling.Core.Sync;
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
    public async Task A_list_gives_the_records_that_can_be_read_and_writes_nothing()
    {
        var plants = await db.GetAllAsync(RecordKinds.Plants);

        Assert.Equal("Monstera", Assert.Single(plants).Nickname);
        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task A_list_with_nothing_unreadable_is_read_in_one_go()
    {
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Good}}","nickname":"Monstera"}""");

        Assert.Single(await db.GetAllAsync(RecordKinds.Plants));

        Assert.Equal(1, browser.Reads);
    }

    [Fact]
    public async Task A_record_left_out_is_logged_once_without_what_it_says()
    {
        await db.GetAllAsync(RecordKinds.Plants);
        await db.GetAllAsync(RecordKinds.Plants);

        var line = Assert.Single(log.Lines);
        Assert.Contains(Bad, line);
        Assert.Contains(RecordKinds.Plants.Name, line);
        Assert.Contains(nameof(JsonException), line);
        Assert.DoesNotContain("secret", line);
        Assert.DoesNotContain("some day", line);
    }

    [Fact]
    public async Task Leaving_one_out_is_told()
    {
        var told = 0;
        db.RecordLeftOut += () => told++;
        Assert.False(db.HasLeftOut);

        await db.GetAllAsync(RecordKinds.Plants);

        Assert.True(db.HasLeftOut);
        Assert.Equal(1, told);
    }

    [Fact]
    public async Task A_read_that_fails_for_another_reason_keeps_its_own_error()
    {
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Good}}"}""");
        browser.GetAllFails = true;
        using var every = EveryRecord.Required();

        await Assert.ThrowsAsync<JSException>(() => db.GetAllAsync(RecordKinds.Plants));
    }

    [Fact]
    public async Task A_read_of_every_record_fails()
    {
        using var every = EveryRecord.Required();

        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAllAsync(RecordKinds.Plants));
    }

    [Fact]
    public async Task Reading_it_by_id_fails()
    {
        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.GetAsync(RecordKinds.Plants, new Guid(Bad)));
    }

    [Fact]
    public async Task A_record_left_out_is_not_written_over()
    {
        await db.GetAllAsync(RecordKinds.Plants);
        var made = new Plant { Id = new Guid(Bad), Nickname = "Another" };

        await Assert.ThrowsAsync<UnreadableRecordException>(() => db.PutAsync(RecordKinds.Plants.Name, made));
        await Assert.ThrowsAsync<UnreadableRecordException>(() =>
            db.PutManyAsync<Plant>(RecordKinds.Plants.Name, [new Plant(), made]));

        Assert.Empty(browser.Written);
    }

    [Fact]
    public async Task It_can_be_written_once_it_reads_again()
    {
        await db.GetAllAsync(RecordKinds.Plants);
        // Sync has brought a version this app reads
        browser.Store(RecordKinds.Plants.Name, $$"""{"id":"{{Bad}}","nickname":"Fixed"}""");

        await db.PutAsync(RecordKinds.Plants.Name, new Plant { Id = new Guid(Bad) });

        Assert.Equal("put", Assert.Single(browser.Written));
    }

    [Fact]
    public async Task A_page_that_reads_after_a_save_still_leaves_it_out()
    {
        var read = new List<Task<List<Plant>>>();
        db.Changed += () => read.Add(db.GetAllAsync(RecordKinds.Plants));
        using var every = EveryRecord.Required();

        await db.PutAsync(RecordKinds.Plants.Name, new Plant { Id = new Guid(Good) });

        Assert.Single(await Assert.Single(read));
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
    public async Task A_backup_is_not_restored_over_it()
    {
        var zip = new MemoryStream();
        using (var archive = new ZipArchive(zip, ZipArchiveMode.Create, leaveOpen: true))
        using (var writer = new StreamWriter(archive.CreateEntry("data.json").Open(), new UTF8Encoding(false)))
            writer.Write($$"""{"app":"Stikling","version":1,"plants":[{"id":"{{Bad}}","nickname":"From the backup"}]}""");
        zip.Position = 0;

        await Assert.ThrowsAsync<UnreadableRecordException>(() => Backup().ImportAsync(zip));

        Assert.Empty(browser.Written);
    }

    private BackupService Backup()
    {
        // Neither a backup nor a restore gets as far as what these are built from
        var sync = new SyncRunner(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!,
            null!, null!, null!, null!, null!, new Adoption([], (_, _) => { }), null!, TimeProvider.System);
        return new BackupService(db, null!, null!, sync, new DeviceFiles(browser), new BackupFolder(browser), null!,
            TimeProvider.System);
    }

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
        private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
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
