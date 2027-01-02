using System.Globalization;
using System.Resources;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Microsoft.JSInterop;

using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.People;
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
        var device = new ImagesOnDevice();
        var backup = BackupOn(device);

        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => backup.ImportAsync(stream, saveFirst: false));

        Assert.Contains("too big", error.Message);
        Assert.Equal(0, device.Snapshots);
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
        var media = new RestoreMedia(zip);
        return (media.Read(id, "full")?.Bytes, media.Read(id, "thumbnail")?.Bytes);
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

    [Theory]
    [InlineData("records")]
    [InlineData("full")]
    [InlineData("thumbnail")]
    [InlineData("file")]
    [InlineData(null)]
    public async Task A_safety_copy_checks_each_required_entry_independently(string? damaged)
    {
        var (photoId, fileId) = (Guid.NewGuid(), Guid.NewGuid());
        var expected = new BackupData
        {
            Photos = [new Photo { Id = photoId }],
            Files = [new AttachedFile { Id = fileId }]
        };
        var part = SafetyPart(photoId, fileId);
        var bytes = JsonSerializer.SerializeToUtf8Bytes(expected, BackupZip.Json);
        if (damaged == "records")
            expected.Photos[0].Id = Guid.NewGuid(); // The same length, but different contents.
        using var stream = Zip(zip =>
        {
            DataJson(zip, JsonSerializer.Serialize(expected, BackupZip.Json));
            if (damaged != "full")
                using (var full = zip.CreateEntry($"photos/{photoId}.webp").Open())
                    full.Write(WebP);
            if (damaged != "thumbnail")
                using (var thumbnail = zip.CreateEntry($"photos/{photoId}-small.webp").Open())
                    thumbnail.Write(WebP);
            if (damaged != "file")
                using (var file = zip.CreateEntry($"files/{fileId}.pdf").Open())
                    file.Write("%PDF-1.7"u8);
        });

        if (damaged is null)
            await BackupService.VerifySafetyPartAsync(stream, bytes, part);
        else
            await Assert.ThrowsAsync<IncompleteSafetyCopyException>(() =>
                BackupService.VerifySafetyPartAsync(stream, bytes, part));
    }

    [Fact]
    public async Task A_full_export_reports_missing_media_but_only_a_safety_copy_stops_the_restore()
    {
        var id = Guid.NewGuid();
        var device = new ImagesOnDevice();
        device.Records["photos"] = $"[{Json(id)}]";
        device.Records["files"] = $"[{Json(id)}]";
        var backup = BackupOn(device);

        var ordinary = await backup.ExportAsync(allowSmall: false);
        Assert.Equal(1, ordinary.MissingPhotos);
        Assert.Equal(1, ordinary.MissingFiles);
        Assert.Single(device.Downloads);
        var message = BackupMessages.Export(ordinary);
        Assert.Contains("missing one or both sizes of 1 photo", message);
        Assert.Contains("1 file couldn't be found", message);
        Assert.Contains("downloads", message);
        Assert.DoesNotContain("saved", message, StringComparison.OrdinalIgnoreCase);

        await Assert.ThrowsAsync<IncompleteSafetyCopyException>(() =>
            backup.ImportAsync(BackupWithImages([id], []), saveFirst: true));
        Assert.Single(device.Downloads);
        Assert.Equal(0, device.Commits);
        Assert.Empty(device.Written);

        await backup.ImportAsync(BackupWithImages([id], []), saveFirst: false);
        Assert.Equal(1, device.Commits);
        Assert.Equal([id], device.Written);
        Assert.Single(device.Downloads);
    }

    [Theory]
    [InlineData("en", "Restore without saving first", "can't undo newer edits", "saved as")]
    [InlineData("da", "Gendan uden at gemme først", "ikke fortryde nyere ændringer", "gemt som")]
    public void The_restore_explanation_and_help_agree_on_the_limits_of_the_copy(
        string language, string button, string limit, string saved)
    {
        var culture = CultureInfo.GetCultureInfo(language);
        string Text(string area, string key) =>
            new ResourceManager($"Stikling.Web.Resources.{area}", typeof(BackupService).Assembly).GetString(key, culture)!;

        var help = Text("Help", "MoveNewPhoneA5");
        Assert.Contains("stikling-before-restore", help);
        Assert.Contains(limit, help);
        Assert.Contains(limit, Text("Account", "BackupRestoreExplainSaved"));
        Assert.Contains("downloads", Text("Account", "BackupRestoreExplainSaved"));
        Assert.Contains("downloads", Text("WhatsNew", "Jan2027SaferRestore"));
        Assert.Equal(button, Text("Account", "BackupRestoreWithoutSaving"));
        Assert.Contains(button, Text("Account", "BackupRestoreCopyIncomplete"));
        Assert.Contains(button, Text("Account", "BackupRestoreConflictingRecords"));
        Assert.Contains(button, help);
        Assert.Contains(language == "en" ? "it saves in your folder" : "gemt i din mappe", help);
        Assert.Contains(language == "en" ? "couldn't save" : "ikke kunne gemme", help);
        Assert.DoesNotContain(saved, Text("Account", "BackupSavedAs"));
        Assert.Contains("downloads", Text("Account", "BackupSavedAs"));
        Assert.Contains("downloads", Text("BackupFolder", "SavedAsParts"));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task Restore_with_or_without_a_copy_checks_the_snapshot_and_only_sends_changed_rows(bool saveFirst)
    {
        var (id, kept) = (Guid.NewGuid(), Guid.NewGuid());
        var device = new ImagesOnDevice { Conflict = true };
        device.Records["plants"] = $$"""[{"id":"{{id}}","createdAt":"2026-01-01T00:00:00.1230000Z","tags":null},{"id":"{{kept}}"}]""";
        var backup = BackupOn(device);
        var data = $$"""{"app":"Stikling","version":1,"plants":[{"id":"{{id}}","nickname":"Fern","updatedAt":"2027-01-01T00:00:00Z"}]}""";
        await Assert.ThrowsAsync<RestoreSourceChangedException>(() =>
            backup.ImportAsync(BackupWithData(data), saveFirst));
        Assert.Equal(1, device.Commits);
        Assert.Equal(saveFirst ? 1 : 0, device.Downloads.Count);
        Assert.DoesNotContain("Fern", device.Records["plants"]);

        device.Conflict = false;
        var summary = await backup.ImportAsync(BackupWithData(data), saveFirst);
        Assert.Equal(1, summary.Updated);
        Assert.Equal(2, device.Snapshots);
        Assert.Equal("Fern", Assert.Single(Assert.Single(device.Changes).Value).GetProperty("nickname").GetString());
    }

    [Fact]
    public async Task A_folder_copy_that_does_not_match_stops_before_writing_and_can_be_retried()
    {
        var device = new ImagesOnDevice { Folder = "Plants", Matches = false };
        device.Records["plants"] = $"[{Json(Guid.NewGuid())}]";
        var backup = BackupOn(device);
        await Assert.ThrowsAsync<IncompleteSafetyCopyException>(() =>
            backup.ImportAsync(BackupWithImages([], []), saveFirst: true));
        Assert.Equal(0, device.Commits);
        Assert.Empty(device.Downloads);

        device.Matches = true;
        await backup.ImportAsync(BackupWithImages([], []), saveFirst: true);
        Assert.Equal(1, device.Commits);
        Assert.Equal(2, device.ReadBack);
        Assert.Equal(2, device.ClosedFolders);
        Assert.Equal(2, device.Releases);
    }

    [Fact]
    public async Task A_split_safety_copy_checks_each_part_and_names_both_destinations()
    {
        // A single plant has more than 512 MiB of photos. Report their sizes
        // separately so the test only needs a few bytes for each image.
        var ids = Enumerable.Range(0, 18).Select(_ => Guid.NewGuid()).ToArray();
        var plant = Guid.NewGuid();
        var device = new ImagesOnDevice(ids) { Folder = "My plants", FolderLimit = 1 };
        device.Records["photos"] = JsonSerializer.Serialize(ids.Select(id =>
            new Photo { Id = id, SubjectType = SubjectType.Plant, SubjectId = plant }), BackupZip.Json);
        foreach (var id in ids)
            device.Sizes[$"photoBlobs/{id}"] = 31_000_000;
        BackupExport? saved = null;
        await BackupOn(device).ImportAsync(BackupWithImages([], []), saveFirst: true, ready: copy => saved = copy);

        Assert.NotNull(saved);
        Assert.Equal(2, saved.Parts);
        Assert.Equal(1, device.ReadBack);
        Assert.Equal(1, device.Destinations);
        Assert.Equal(1, device.ClosedFolders);
        Assert.StartsWith("stikling-before-restore", Assert.Single(device.Downloads));
        foreach (var message in new[] { BackupMessages.Export(saved), BackupMessages.SafetyCopy(saved) })
        {
            Assert.Contains("My plants", message);
            Assert.Contains("downloads", message);
        }

        // Ordinary backups still keep one plant together for its readable page.
        var ordinary = await BackupOn(device).ExportAsync();
        Assert.Equal(1, ordinary.Parts);
        Assert.Equal(0, ordinary.MissingPhotos);
    }

    private sealed class OversizedPart : MemoryStream
    {
        public override long Length => 512L * 1024 * 1024 + 1;
    }

    [Fact]
    public async Task A_part_larger_than_the_picker_allows_cannot_count_as_a_safety_copy()
    {
        using var tooLarge = new OversizedPart();
        var error = await Assert.ThrowsAsync<IncompleteSafetyCopyException>(() =>
            BackupService.VerifySafetyPartAsync(tooLarge, [], SafetyPart(Guid.NewGuid(), Guid.NewGuid())));
        Assert.True(error.TooLarge);
    }

    [Fact]
    public async Task A_collection_switch_before_saving_the_copy_stops_both_the_download_and_the_restore()
    {
        var device = new ImagesOnDevice { Current = false };
        device.Records["plants"] = $"[{Json(Guid.NewGuid())}]";
        await Assert.ThrowsAsync<RestoreSourceChangedException>(() =>
            BackupOn(device).ImportAsync(BackupWithImages([], []), saveFirst: true));
        Assert.Empty(device.Downloads);
        Assert.Equal(0, device.Commits);
        Assert.Equal(1, device.Releases);
    }

    [Fact]
    public async Task Conflicting_stored_records_stop_the_copy_and_allow_an_explicit_retry()
    {
        var device = new ImagesOnDevice { ConflictingRecords = true };
        var backup = BackupOn(device);
        var id = Guid.NewGuid();
        device.Records["files"] = $"[{Json(id)}]";
        var error = await Assert.ThrowsAsync<IncompleteSafetyCopyException>(() =>
            backup.ImportAsync(BackupWithImages([], [id]), saveFirst: true));
        Assert.True(error.ConflictingRecords);
        Assert.Empty(device.Downloads);
        Assert.Equal(0, device.Commits);

        await backup.ImportAsync(BackupWithImages([], [id]), saveFirst: false);
        Assert.Equal(1, device.Commits);
    }

    [Theory]
    [InlineData("restoreSnapshot")]
    [InlineData("commitRestore")]
    public async Task A_busy_lock_stops_before_writing_and_allows_a_retry(string step)
    {
        var device = new ImagesOnDevice { BusyAt = step };
        device.Records["plants"] = $"[{Json(Guid.NewGuid())}]";
        var backup = BackupOn(device);
        await Assert.ThrowsAsync<RestoreBusyException>(() =>
            backup.ImportAsync(BackupWithImages([], []), saveFirst: true));
        Assert.Equal(0, device.Commits);
        Assert.Equal(step == "commitRestore" ? 1 : 0, device.Downloads.Count);
        Assert.Equal(device.Snapshots, device.Releases);
        device.BusyAt = null;
        await backup.ImportAsync(BackupWithImages([], []), saveFirst: true);
        Assert.Equal(1, device.Commits);
        Assert.Equal(device.Snapshots, device.Releases);
    }

    [Theory]
    [InlineData("en", "1 missing attachment")]
    [InlineData("da", "1 vedhæftet fil")]
    public async Task An_attachment_restored_without_any_record_changes_is_reported(string language, string expected)
    {
        var device = new ImagesOnDevice();
        var id = Guid.NewGuid();
        device.Records["files"] = $"[{Json(id)}]";
        using var part = Zip(zip =>
        {
            DataJson(zip, $$"""{"app":"Stikling","version":1,"files":[{{Json(id)}}]}""");
            using var entry = zip.CreateEntry($"files/{id}.pdf").Open();
            entry.Write("%PDF-1.7"u8);
        });
        var summary = await BackupOn(device).ImportAsync(part, saveFirst: false);
        Assert.False(summary.ChangedRecords);
        Assert.Equal(1, summary.Files);
        var before = CultureInfo.CurrentUICulture;
        try
        {
            CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
            Assert.Contains(expected, BackupMessages.Import(summary));
        }
        finally
        {
            CultureInfo.CurrentUICulture = before;
        }
    }

    [Fact]
    public async Task An_empty_collection_still_uses_a_snapshot_without_creating_a_safety_copy()
    {
        var device = new ImagesOnDevice();
        var summary = await BackupOn(device).ImportAsync(BackupWithImages([Guid.NewGuid()], []), saveFirst: true);
        Assert.Equal(1, device.Snapshots);
        Assert.Equal(1, device.Commits);
        Assert.Empty(device.Downloads);
        Assert.Equal(1, summary.Added);
        Assert.Equal(1, summary.Photos);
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

        await BackupOn(device).ImportAsync(BackupWithImages([gone, live], [gone, live]), saveFirst: false);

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
        await backup.ImportAsync(first, saveFirst: false);
        Assert.Equal(thumbnail, device.Thumbnails.GetValueOrDefault(firstPhoto));
        Assert.Null(device.Thumbnails.GetValueOrDefault(secondPhoto));

        using var second = Part(secondPhoto);
        // The first part lacks some images, so a complete safety copy is impossible.
        await Assert.ThrowsAsync<IncompleteSafetyCopyException>(() => backup.ImportAsync(second, saveFirst: true));
        Assert.Equal(1, device.Commits);
        second.Position = 0;
        await backup.ImportAsync(second, saveFirst: false);
        Assert.Equal(2, device.Commits);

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

        await Assert.ThrowsAsync<JSException>(() => backup.ImportAsync(zip(), saveFirst: false));
        Assert.Empty(device.Queued);
        Assert.Contains("2026-01-02", device.Records["files"]);

        device.Full = false;
        await backup.ImportAsync(zip(), saveFirst: false);

        Assert.Equal([missing], device.Written);
        Assert.Contains(("photos", kept), device.Queued);
        Assert.Contains(("files", kept), device.Queued);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_chosen_backup_stays_with_its_original_main_database_session(bool saveFirst)
    {
        var device = new ImagesOnDevice();
        var backup = BackupOn(device);
        var target = await backup.ChooseRestoreTargetAsync();
        device.Session = "new account";

        await Assert.ThrowsAsync<RestoreSourceChangedException>(() =>
            backup.ImportAsync(BackupWithImages([Guid.NewGuid()], []), saveFirst, target: target));

        Assert.Empty(device.Downloads);
        Assert.Equal(0, device.Commits);
    }

    [Fact]
    public async Task An_editor_who_lost_access_during_the_copy_cannot_commit_or_retry_as_a_viewer()
    {
        var person = Guid.NewGuid();
        var id = Guid.NewGuid();
        var editor = new RegisteredCollection(id, "Garden", CollectionRole.Editor, false, false);
        var device = new ImagesOnDevice { Registry = new CollectionRegistry(person, null, id, [editor]) };
        device.Records["plants"] = $"[{Json(Guid.NewGuid())}]";
        var files = new DeviceFiles(device);
        var account = new AccountService(device, null!, files, new AccountSettings(null, null, null));
        var collections = new CollectionsService(files, account, null!, new IndexedDbSyncStore(device), null!, device);
        var backup = BackupOn(device, collections);
        var target = await backup.ChooseRestoreTargetAsync();
        var registry = await collections.GetRegistryAsync();
        Assert.NotNull(registry);
        await Assert.ThrowsAsync<RestoreSourceChangedException>(() =>
            backup.ImportAsync(BackupWithImages([], []), true, _ =>
                registry.Collections[0] = editor with { Role = CollectionRole.Viewer }, target));

        Assert.Single(device.Downloads);
        Assert.Equal(0, device.Commits);
        Assert.Equal(1, device.Releases);
        await Assert.ThrowsAsync<RestoreSourceChangedException>(() =>
            backup.ImportAsync(BackupWithImages([], []), false));
        Assert.Equal(1, device.Snapshots);
    }

    private static BackupService BackupOn(ImagesOnDevice device, CollectionsService? collections = null)
    {
        var sync = new SyncRunner(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!,
            null!, null!, null!, null!, null!, new Adoption([], (_, _) => { }), device, TimeProvider.System);
        var files = new DeviceFiles(device);
        return new BackupService(new IndexedDb(device), new PhotoService(device, null!, TimeProvider.System),
            new AttachmentService(device, null!), sync, files, new BackupFolder(device),
            collections ?? new CollectionsService(files, null!, null!, null!, null!, device), TimeProvider.System);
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
        public bool Conflict { get; set; }
        public bool ConflictingRecords { get; set; }
        public string? BusyAt { get; set; }
        public bool Current { get; set; } = true;
        public string Session { get; set; } = "local";
        public CollectionRegistry? Registry { get; set; }
        public int Releases { get; set; }
        public Dictionary<string, long> Sizes { get; } = here.SelectMany(id =>
            new[] { $"photoBlobs/{id}", $"photoBlobs/{id}:thumb", $"fileBlobs/{id}" })
            .ToDictionary(key => key, _ => (long)WebP.Length);
        public string? Folder { get; set; }
        public int Destinations { get; set; }
        public int ClosedFolders { get; set; }
        public int FolderLimit { get; set; } = int.MaxValue;
        public bool Matches { get; set; } = true;
        public int ReadBack { get; set; }
        public List<string> Downloads { get; } = [];
        public int Snapshots { get; set; }
        public int Commits { get; set; }
        public IReadOnlyDictionary<string, List<JsonElement>> Changes { get; set; } = new Dictionary<string, List<JsonElement>>();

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
                if (identifier == device.BusyAt) throw new JSException("RestoreBusy");
                object? answer = null;
                switch (identifier)
                {
                    case "getAll":
                        return ValueTask.FromResult(JsonSerializer.Deserialize<TValue>(device.Records.GetValueOrDefault((string)args![0]!) ?? "[]", Web)!);
                    case "release":
                        device.Releases++;
                        break;
                    case "isCurrent":
                        answer = device.Current;
                        break;
                    case "mediaSizes":
                        answer = device.Sizes;
                        break;
                    case "restoreTarget":
                        answer = device.Session;
                        break;
                    case "restoreSnapshot":
                        if (!Equals(args![3], device.Session))
                            throw new JSException("RestoreSourceChanged");
                        if (device.ConflictingRecords && args![2] is true)
                            throw new JSException("RestoreConflictingRecords");
                        device.Snapshots++;
                        answer = new Module(device, "snapshot");
                        break;
                    case "commitRestore":
                        Assert.Equal("snapshot", path);
                        device.Commits++;
                        if (device.Conflict) throw new JSException("RestoreSourceChanged");
                        if (device.Full) throw new JSException("QuotaExceededError");
                        device.Changes = (IReadOnlyDictionary<string, List<JsonElement>>)args![0]!;
                        var media = ((DotNetObjectReference<RestoreMedia>)args[3]!).Value;
                        foreach (var id in (Guid[])args[1]!)
                        {
                            device.Queued.Add(("photos", id));
                            if (!device.Originals.ContainsKey(id) && media.Read(id, "full") is { } full)
                            {
                                device.Originals[id] = full.Bytes;
                                device.Written.Add(id);
                            }
                            if (!device.Thumbnails.ContainsKey(id) && media.Read(id, "thumbnail") is { } thumb)
                                device.Thumbnails[id] = thumb.Bytes;
                        }
                        var files = 0;
                        foreach (var id in (Guid[])args[2]!)
                        {
                            if (!device.storedFiles.Contains(id) && media.Read(id, "file") is not null)
                            {
                                device.storedFiles.Add(id);
                                files++;
                            }
                            if (device.storedFiles.Contains(id))
                                device.Queued.Add(("files", id));
                        }
                        var result = new { photos = device.Written.Count, files };
                        return ValueTask.FromResult(JsonSerializer.Deserialize<TValue>(JsonSerializer.Serialize(result), Web)!);
                    case "count":
                        answer = device.Records.ContainsKey((string)args![0]!) ? 1L : 0L;
                        break;
                    case "mainCollectionId":
                        answer = device.Registry?.MainCollectionId;
                        break;
                    case "get" when device.Registry is { } registry:
                        answer = (string)args![0]! switch
                        {
                            "signed-in" => "yes",
                            "current-person" => registry.PersonId.ToString(),
                            var key when key == CollectionRegistry.KeyFor(registry.PersonId) => registry.ToJson(),
                            _ => null
                        };
                        break;
                    case "get":
                        answer = "0";
                        break;
                    case "downloadStream":
                        device.Downloads.Add((string)args![0]!);
                        break;
                    case "destination":
                        if (device.Folder is not null)
                        {
                            device.Destinations++;
                            answer = new Module(device, "destination");
                        }
                        break;
                    case "getName":
                        Assert.Equal("destination", path);
                        answer = device.Folder;
                        break;
                    case "requestPermission":
                        Assert.Equal("destination", path);
                        answer = true;
                        break;
                    case "write":
                        Assert.Equal("destination", path);
                        answer = device.FolderLimit-- > 0 ? args![0] : null;
                        break;
                    case "matches":
                        Assert.Equal("destination", path);
                        device.ReadBack++;
                        answer = device.Matches;
                        break;
                    case "getBytes" when kind == "photos":
                        var images = (bool)args![1]! ? device.Thumbnails : device.Originals;
                        answer = images.GetValueOrDefault((Guid)args[0]!);
                        break;
                    case "getBytes" when device.storedFiles.Contains((Guid)args![0]!):
                        answer = "%PDF-1.7"u8.ToArray();
                        break;
                }
                return ValueTask.FromResult(answer is null ? default! : (TValue)answer);
            }

            public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
                InvokeAsync<TValue>(identifier, args);

            public ValueTask DisposeAsync()
            {
                if (path == "destination") device.ClosedFolders++;
                return ValueTask.CompletedTask;
            }
        }
    }
}
