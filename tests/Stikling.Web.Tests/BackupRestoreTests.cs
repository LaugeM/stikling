using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Microsoft.JSInterop;

using Stikling.Core.Backup;
using Stikling.Core.Models;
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
    public async Task A_safety_copy_is_incomplete_when_live_media_are_missing()
    {
        var (photoId, fileId) = (Guid.NewGuid(), Guid.NewGuid());
        var expected = new BackupData
        {
            Photos = [new Photo { Id = photoId }],
            Files = [new AttachedFile { Id = fileId }]
        };
        var part = SafetyPart(photoId, fileId);
        using var stream = Zip(zip => DataJson(zip, JsonSerializer.Serialize(expected, BackupZip.Json)));

        await Assert.ThrowsAsync<IncompleteSafetyCopyException>(() =>
            BackupService.VerifySafetyPartAsync(stream, expected, part));
    }

    [Fact]
    public async Task A_safety_copy_verification_checks_the_records_and_both_photo_sizes()
    {
        var (photoId, fileId) = (Guid.NewGuid(), Guid.NewGuid());
        var expected = new BackupData
        {
            Photos = [new Photo { Id = photoId }],
            Files = [new AttachedFile { Id = fileId }]
        };
        var part = SafetyPart(photoId, fileId);
        using var stream = Zip(zip =>
        {
            DataJson(zip, JsonSerializer.Serialize(expected, BackupZip.Json));
            using (var full = zip.CreateEntry($"photos/{photoId}.webp").Open())
                full.Write(WebP);
            using (var thumbnail = zip.CreateEntry($"photos/{photoId}-small.webp").Open())
                thumbnail.Write(WebP);
            using var file = zip.CreateEntry($"files/{fileId}.pdf").Open();
            file.Write("%PDF-1.7"u8);
        });

        await BackupService.VerifySafetyPartAsync(stream, expected, part);
        var differentRecords = new BackupData();
        using var damaged = Zip(zip =>
        {
            DataJson(zip, JsonSerializer.Serialize(differentRecords, BackupZip.Json));
            using var full = zip.CreateEntry($"photos/{photoId}.webp").Open();
            full.Write(WebP);
        });
        await Assert.ThrowsAsync<IncompleteSafetyCopyException>(() =>
            BackupService.VerifySafetyPartAsync(damaged, expected, part));
    }

    private static BackupPart SafetyPart(Guid photoId, Guid fileId) =>
        new(1, new HashSet<Guid>(), new HashSet<Guid>(), new HashSet<Guid> { photoId }, new HashSet<Guid> { fileId });

    [Fact]
    public async Task Photos_and_files_brought_back_are_sent_again_when_they_were_still_here()
    {
        var (gone, live) = (Guid.NewGuid(), Guid.NewGuid());
        var device = new ImagesOnDevice(gone, live);
        device.Records["files"] = $"[{Json(gone, deleted: true)},{Json(live)}]";
        device.Records["photos"] = $"[{Json(gone, deleted: true)},{Json(live)}]";

        await BackupOn(device).ImportAsync(BackupWithImages([gone, live], [gone, live]));

        // The server dropped its copies with the deletion. A sync takes the ones it still has off the list
        Assert.Equal([("photos", gone), ("photos", live), ("files", gone), ("files", live)], device.Queued);
        Assert.Empty(device.Written);
    }

    [Fact]
    public async Task A_later_backup_part_restores_its_thumbnail_even_if_the_original_is_already_here()
    {
        var (fern, palm) = (Guid.NewGuid(), Guid.NewGuid());
        var (firstPhoto, secondPhoto) = (Guid.NewGuid(), Guid.NewGuid());
        var data = new BackupData
        {
            Plants = [new() { Id = fern, Nickname = "Test fern" }, new() { Id = palm, Nickname = "Test palm" }],
            Photos = [new() { Id = firstPhoto, SubjectId = fern }, new() { Id = secondPhoto, SubjectId = palm }]
        };
        // Solid green synthetic WebP images, 2 by 2 and 1 by 1 pixels respectively.
        var original = Convert.FromBase64String("UklGRjgAAABXRUJQVlA4ICwAAADQAQCdASoCAAIAAgA0JaACdLoB+AADsAD+8Gyv/ylXgsbo8/+dg9l371EAAA==");
        var thumbnail = Convert.FromBase64String("UklGRjgAAABXRUJQVlA4ICwAAADQAQCdASoBAAEAAgA0JaACdLoB+AADsAD+8Gyv/ylXgsbo8/+dg9l371EAAA==");
        // A split small backup repeats all the metadata but keeps each thumbnail in its own part.
        MemoryStream Part(Guid photo) => Zip(zip =>
        {
            DataJson(zip, JsonSerializer.Serialize(data, BackupZip.Json));
            using var entry = zip.CreateEntry(BackupZip.PhotoPath(photo, thumbnail: true, extension: "webp")).Open();
            entry.Write(thumbnail);
        });

        var device = new ImagesOnDevice();
        device.Records["plants"] = JsonSerializer.Serialize(data.Plants, BackupZip.Json);
        device.Records["photos"] = JsonSerializer.Serialize(data.Photos, BackupZip.Json);
        device.Originals[secondPhoto] = original;
        var backup = BackupOn(device);
        using var first = Part(firstPhoto);
        await backup.ImportAsync(first);
        Assert.Equal(thumbnail, device.Thumbnails.GetValueOrDefault(firstPhoto));
        Assert.Null(device.Thumbnails.GetValueOrDefault(secondPhoto));

        using var second = Part(secondPhoto);
        await backup.ImportAsync(second);

        Assert.Equal(thumbnail, device.Thumbnails.GetValueOrDefault(secondPhoto));
        Assert.Equal(original, device.Originals[secondPhoto]);
    }

    [Fact]
    public async Task A_restore_tried_again_after_the_storage_ran_out_sends_what_was_still_here()
    {
        var (kept, missing) = (Guid.NewGuid(), Guid.NewGuid());
        var device = new ImagesOnDevice(kept) { Full = true };
        device.Records["files"] = $"[{Json(kept, deleted: true)}]";
        device.Records["photos"] = $"[{Json(kept, deleted: true)}]";
        var backup = BackupOn(device);
        // The missing photo comes first, so nothing after it is reached
        var zip = () => BackupWithImages([missing, kept], [kept]);

        await Assert.ThrowsAsync<JSException>(() => backup.ImportAsync(zip()));
        Assert.Empty(device.Queued);
        // The records were saved before that, so the second try finds them as they should be
        Assert.DoesNotContain("2026-01-02", device.Records["files"]);

        device.Full = false;
        await backup.ImportAsync(zip());

        Assert.Equal([missing], device.Written);
        Assert.Contains(("photos", kept), device.Queued);
        Assert.Contains(("files", kept), device.Queued);
    }

    private static BackupService BackupOn(ImagesOnDevice device)
    {
        var sync = new SyncRunner(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!,
            null!, null!, null!, null!, null!, new Adoption([], (_, _) => { }), device, TimeProvider.System);
        return new BackupService(new IndexedDb(device), new PhotoService(device, null!, TimeProvider.System), new AttachmentService(device, null!), sync, null!, null!, null!, TimeProvider.System);
    }

    private static string Json(Guid id, bool deleted = false) =>
        $$"""{"id":"{{id}}","name":"receipt.pdf","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-01T00:00:00Z","deletedAt":{{(deleted ? "\"2026-01-02T00:00:00Z\"" : "null")}}}""";

    private static MemoryStream BackupWithImages(Guid[] photos, Guid[] files) => Zip(zip =>
    {
        DataJson(zip, $$"""{"app":"Stikling","version":1,"photos":[{{string.Join(",", photos.Select(id => Json(id)))}}],"files":[{{string.Join(",", files.Select(id => Json(id)))}}]}""");
        foreach (var id in photos)
        {
            using var entry = zip.CreateEntry($"photos/{id}.webp").Open();
            entry.Write(WebP);
        }
    });

    /// <summary>A device with these records, and the bytes of the photos and files with these ids.</summary>
    private sealed class ImagesOnDevice(params Guid[] here) : IJSRuntime
    {
        private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);
        private readonly HashSet<Guid> storedFiles = [.. here];
        public Dictionary<Guid, byte[]> Originals { get; } = here.ToDictionary(id => id, _ => WebP);
        public Dictionary<Guid, byte[]> Thumbnails { get; } = here.ToDictionary(id => id, _ => WebP);

        public Dictionary<string, string> Records { get; } = [];
        public List<(string Kind, Guid Id)> Queued { get; } = [];
        public List<Guid> Written { get; } = [];
        public bool Full { get; set; }

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args) => identifier == "import"
            ? ValueTask.FromResult((TValue)(object)new Module(this, (string)args![0]!))
            : ValueTask.FromResult(default(TValue)!);

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
            InvokeAsync<TValue>(identifier, args);

        private sealed class Module(ImagesOnDevice device, string path) : IJSObjectReference
        {
            private readonly string kind = path.Contains("photos") ? "photos" : "files";

            public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args)
            {
                object? answer = null;
                switch (identifier)
                {
                    case "getAll":
                        return ValueTask.FromResult(JsonSerializer.Deserialize<TValue>(device.Records.GetValueOrDefault((string)args![0]!) ?? "[]", Web)!);
                    case "putMany":
                        device.Records[(string)args![0]!] = JsonSerializer.Serialize(args[1], Web);
                        break;
                    case "putBytes" when device.Full:
                        throw new JSException("QuotaExceededError");
                    case "putBytes" when kind == "photos":
                        var photoId = (Guid)args![0]!;
                        if (args[1] is byte[] full) device.Originals[photoId] = full;
                        if (args[2] is byte[] thumb) device.Thumbnails[photoId] = thumb;
                        device.Written.Add(photoId);
                        break;
                    case "putBytes":
                        device.storedFiles.Add((Guid)args![0]!);
                        device.Written.Add((Guid)args[0]!);
                        break;
                    case "queueUpload":
                        device.Queued.Add((kind, (Guid)args![0]!));
                        break;
                    case "getBytes" when kind == "photos":
                        var images = (bool)args![1]! ? device.Thumbnails : device.Originals;
                        answer = images.GetValueOrDefault((Guid)args[0]!);
                        break;
                    case "getBytes" when device.storedFiles.Contains((Guid)args![0]!):
                        answer = "%PDF-1.7"u8.ToArray();
                        break;
                    default:
                        if (typeof(TValue) == typeof(bool))
                            answer = args is [Guid id, ..] && (kind == "photos"
                                ? device.Originals.ContainsKey(id) : device.storedFiles.Contains(id));
                        break;
                }
                return ValueTask.FromResult(answer is null ? default! : (TValue)answer);
            }

            public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
                InvokeAsync<TValue>(identifier, args);

            public ValueTask DisposeAsync() => ValueTask.CompletedTask;
        }
    }
}
