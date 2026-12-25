using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Microsoft.JSInterop;

using Stikling.Core.Backup;
using Stikling.Core.Sync;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>What a backup ZIP is allowed to hold: the checks that run before anything is restored.</summary>
public class BackupRestoreTests
{
    private static MemoryStream Zip(Action<ZipArchive> fill)
    {
        var stream = new MemoryStream();
        using (var zip = new ZipArchive(stream, ZipArchiveMode.Create, leaveOpen: true))
            fill(zip);
        stream.Position = 0;
        return stream;
    }

    private static void DataJson(ZipArchive zip, string json)
    {
        using var writer = new StreamWriter(zip.CreateEntry("data.json").Open(), new UTF8Encoding(false));
        writer.Write(json);
    }

    private static MemoryStream BackupWithData(string json) => Zip(zip => DataJson(zip, json));

    [Fact]
    public async Task A_minimal_backup_reads()
    {
        var data = await BackupService.ReadAsync(BackupWithData("""{"app":"Stikling","version":1}"""));

        Assert.Equal("Stikling", data.App);
        Assert.Equal(BackupData.CurrentVersion, data.Version);
        Assert.Empty(data.Plants);
    }

    [Fact]
    public async Task A_backup_whose_data_json_starts_with_a_byte_order_mark_reads()
    {
        var stream = Zip(zip =>
        {
            using var writer = new StreamWriter(zip.CreateEntry("data.json").Open(), Encoding.UTF8);
            writer.Write("""{"app":"Stikling","version":1}""");
        });

        var data = await BackupService.ReadAsync(stream);

        Assert.Equal("Stikling", data.App);
    }

    [Fact]
    public async Task A_backup_from_another_app_is_refused()
    {
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            BackupService.ReadAsync(BackupWithData("""{"app":"Other","version":1}""")));
    }

    [Fact]
    public async Task A_backup_without_a_version_is_refused()
    {
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            BackupService.ReadAsync(BackupWithData("""{"app":"Stikling","version":0}""")));
    }

    [Fact]
    public async Task A_backup_from_a_newer_version_is_refused()
    {
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            BackupService.ReadAsync(BackupWithData("""{"app":"Stikling","version":99}""")));
    }

    [Fact]
    public async Task A_backup_with_a_null_list_is_refused()
    {
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            BackupService.ReadAsync(BackupWithData("""{"app":"Stikling","version":1,"plants":null}""")));
    }

    [Fact]
    public async Task A_backup_with_a_record_without_an_id_is_refused()
    {
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            BackupService.ReadAsync(BackupWithData(
                """{"app":"Stikling","version":1,"plants":[{"id":"00000000-0000-0000-0000-000000000000","nickname":"Monstera"}]}""")));
    }

    [Fact]
    public async Task A_zip_without_data_json_is_refused()
    {
        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            BackupService.ReadAsync(Zip(zip => zip.CreateEntry("something-else.txt"))));
    }

    [Fact]
    public async Task A_data_json_bigger_than_the_cap_is_refused_without_reading_it_all()
    {
        var stream = Zip(zip =>
        {
            using var entry = zip.CreateEntry("data.json").Open();
            var chunk = new byte[64 * 1024];
            Array.Fill(chunk, (byte)'a');
            // One byte past the 100 MB cap, written in chunks so the test doesn't hold it all at once
            for (var written = 0L; written <= 100L * 1024 * 1024; written += chunk.Length)
                entry.Write(chunk, 0, chunk.Length);
        });

        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => BackupService.ReadAsync(stream));
        Assert.Contains("too big", error.Message);
    }

    [Fact]
    public async Task A_restore_with_an_oversized_photo_is_refused_before_anything_is_written()
    {
        var id = Guid.NewGuid();
        var stream = Zip(zip =>
        {
            DataJson(zip, $$"""{"app":"Stikling","version":1,"photos":[{"id":"{{id}}"}]}""");
            using var entry = zip.CreateEntry($"photos/{id}.webp").Open();
            var chunk = new byte[1024 * 1024];
            for (var megabytes = 0; megabytes <= 32; megabytes++)
                entry.Write(chunk, 0, chunk.Length);
        });
        // Nothing to write with, so getting as far as writing would fail in another way
        var backup = new BackupService(null!, null!, null!, null!, null!, null!, null!, TimeProvider.System);

        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => backup.ImportAsync(stream));

        Assert.Contains("too big", error.Message);
    }

    [Fact]
    public void A_backup_with_a_full_size_photo_is_not_a_small_one()
    {
        var withFull = Zip(zip => zip.CreateEntry($"photos/{Guid.NewGuid()}.webp"));
        var onlySmall = Zip(zip => zip.CreateEntry($"photos/{Guid.NewGuid()}-small.webp"));
        var none = Zip(_ => { });

        Assert.True(BackupService.HasFullSizePhotos(withFull));
        Assert.False(BackupService.HasFullSizePhotos(onlySmall));
        Assert.False(BackupService.HasFullSizePhotos(none));
    }

    private static readonly byte[] WebP = [.. "RIFF"u8, 0, 0, 0, 0, .. "WEBP"u8, 1];
    private static readonly byte[] Jpeg = [0xFF, 0xD8, 0xFF, 1];
    private static readonly byte[] Damaged = [1, 2, 3, 4];

    private static async Task<(byte[]? Full, byte[]? Thumbnail)> ImagesAsync(Guid id, params (string Path, byte[] Bytes)[] entries)
    {
        await using var stream = Zip(zip =>
        {
            foreach (var (path, bytes) in entries)
            {
                using var entry = zip.CreateEntry(path).Open();
                entry.Write(bytes);
            }
        });
        using var zip = new ZipArchive(stream, ZipArchiveMode.Read);
        return await BackupService.ReadImagesAsync(zip, id);
    }

    [Fact]
    public async Task A_photo_the_backup_only_has_in_the_small_size_reads_as_its_thumbnail()
    {
        var id = Guid.NewGuid();

        var (full, thumbnail) = await ImagesAsync(id, ($"photos/{id}-small.webp", WebP));

        Assert.Null(full);
        Assert.Equal(WebP, thumbnail);
    }

    [Fact]
    public async Task A_damaged_full_size_photo_doesnt_take_its_thumbnail_with_it()
    {
        var id = Guid.NewGuid();

        var (full, thumbnail) = await ImagesAsync(id, ($"photos/{id}.webp", Damaged), ($"photos/{id}-small.jpg", Jpeg));

        Assert.Null(full);
        Assert.Equal(Jpeg, thumbnail);
    }

    [Fact]
    public async Task A_damaged_thumbnail_is_left_out()
    {
        var id = Guid.NewGuid();

        var (full, thumbnail) = await ImagesAsync(id, ($"photos/{id}.jpg", Jpeg), ($"photos/{id}-small.webp", Damaged));

        Assert.Equal(Jpeg, full);
        Assert.Null(thumbnail);
    }

    [Fact]
    public async Task Bytes_the_app_cant_read_arent_written_to_a_backup()
    {
        using var stream = new MemoryStream();
        using var zip = new ZipArchive(stream, ZipArchiveMode.Create, leaveOpen: true);

        Assert.Null(await BackupZip.AddPhotoAsync(zip, Guid.NewGuid(), thumbnail: false, Damaged));
        Assert.Null(await BackupZip.AddPhotoAsync(zip, Guid.NewGuid(), thumbnail: true, []));
        Assert.Null(await BackupZip.AddFileAsync(zip, Guid.NewGuid(), Damaged));
        Assert.EndsWith(".webp", await BackupZip.AddPhotoAsync(zip, Guid.NewGuid(), thumbnail: false, WebP));

        zip.Dispose();
        using var written = new ZipArchive(stream, ZipArchiveMode.Read);
        Assert.Single(written.Entries);
    }

    [Fact]
    public async Task A_file_brought_back_is_sent_again_when_its_bytes_were_still_here()
    {
        var (gone, live) = (Guid.NewGuid(), Guid.NewGuid());
        var device = new FilesOnDevice($$"""[{{FileJson(gone, "\"2026-01-02T00:00:00Z\"")}},{{FileJson(live, "null")}}]""");
        var sync = new SyncRunner(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!,
            null!, null!, null!, null!, null!, new Adoption([], (_, _) => { }), device, TimeProvider.System);
        var backup = new BackupService(new IndexedDb(device), null!, new AttachmentService(device, null!), sync, null!, null!, null!, TimeProvider.System);

        await backup.ImportAsync(BackupWithData(
            $$"""{"app":"Stikling","version":1,"files":[{{FileJson(gone, "null")}},{{FileJson(live, "null")}}]}"""));

        // The server dropped its copy with the deletion, and has the other one
        Assert.Equal([gone], device.Queued);
    }

    private static string FileJson(Guid id, string deletedAt) =>
        $$"""{"id":"{{id}}","name":"receipt.pdf","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z","deletedAt":{{deletedAt}}}""";

    /// <summary>A device with these files, and bytes for every one.</summary>
    private sealed class FilesOnDevice(string files) : IJSRuntime, IJSObjectReference
    {
        private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);

        public List<Guid> Queued { get; } = [];

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args)
        {
            switch (identifier)
            {
                case "import":
                    return ValueTask.FromResult((TValue)(object)this);
                case "getAll":
                    return ValueTask.FromResult(JsonSerializer.Deserialize<TValue>((string)args![0]! == "files" ? files : "[]", Web)!);
                case "getBytes":
                    return ValueTask.FromResult((TValue)(object)"%PDF-1.7"u8.ToArray());
                case "putBytes":
                    Queued.Add((Guid)args![0]!);
                    return ValueTask.FromResult(default(TValue)!);
                default:
                    return ValueTask.FromResult(typeof(TValue) == typeof(bool) ? (TValue)(object)true : default!);
            }
        }

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
            InvokeAsync<TValue>(identifier, args);

        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}
