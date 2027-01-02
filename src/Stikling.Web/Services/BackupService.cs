using System.Globalization;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Rooms;
using Stikling.Core.Sync;

namespace Stikling.Web.Services;

/// <summary>The open database, the person's access and the browser session when the file was chosen.</summary>
public sealed record RestoreTarget(Guid? DatabaseId, MemberAccess Access, string Session);

/// <summary>What a restore did, for the line shown afterwards.</summary>
/// <param name="BroughtBack">Things deleted on this device that the backup still had.</param>
/// <param name="Photos">Images put back because they were missing here.</param>
/// <param name="Files">Attachments whose bytes were missing here.</param>
public sealed record ImportSummary(int Added, int Updated, int BroughtBack, int Kept, int Photos, int Files)
{
    /// <summary>True when any records changed. Media alone can come back without one.</summary>
    public bool ChangedRecords => Added > 0 || Updated > 0 || BroughtBack > 0;
}

/// <summary>What a backup made: what it holds, how many ZIP files it was split into, and whether it was made without the full size photos.</summary>
/// <param name="Folder">The name of the folder the backup was saved in, or null when it was downloaded.</param>
/// <param name="FirstFile">The name the first file was saved or downloaded as, which is what the folder gave it when an old one was already there.</param>
/// <param name="FolderFailed">True when a folder is set but couldn't be written to, so the backup was downloaded instead.</param>
/// <param name="MissingPhotos">Photos whose images weren't on this device, so they aren't in the backup.</param>
/// <param name="MissingFiles">Attached files whose bytes weren't on this device, so they aren't in the backup.</param>
public sealed record BackupExport(BackupCounts Counts, int Parts, bool Small, string? Folder = null, bool FolderFailed = false, string? FirstFile = null, int MissingPhotos = 0, int MissingFiles = 0);

public sealed class IncompleteSafetyCopyException(Exception? cause = null, bool tooLarge = false) : InvalidOperationException("The safety copy could not be verified.", cause)
{
    public bool TooLarge { get; } = tooLarge;
    public bool ConflictingRecords { get; init; }
}

/// <summary>How many photos went into the photo folders download, and how many couldn't be found on this device.</summary>
public sealed record PhotoFolderSummary(int Added, int Skipped);

/// <summary>
/// Backup to a ZIP file and back again. The ZIP holds data.json with everything the app
/// stores, plus the photos as ordinary .webp or .jpg files, whichever each was saved as, so the pictures are usable on their own,
/// and the attached files under files/ as the PDFs and images they are.
/// </summary>
public sealed class BackupService(IndexedDb db, PhotoService photos, AttachmentService attachments, SyncRunner sync, DeviceFiles files, BackupFolder folder, CollectionsService collections, TimeProvider time)
{
    public const long MaxRestoreBytes = 512L * 1024 * 1024;
    internal const string DataFile = BackupZip.DataFile;

    private static JsonSerializerOptions Json => BackupZip.Json;

    /// <summary>Raised after a restore, so what the layout shows (like the count of open pest cases) can look again.</summary>
    public event Action? Restored;

    /// <summary>
    /// True when the device has anything a restore could remove or overwrite, deleted records included.
    /// Only the kinds of record with <see cref="RecordKind.IsContent"/> count.
    /// </summary>
    public async Task<bool> HasAnythingToSaveAsync()
    {
        // Counted in the store itself, so no record is read and deserialised just to see that there is one
        var counts = await Task.WhenAll(RecordKinds.All.Where(k => k.IsContent).Select(k => db.CountAsync(k.Name)));
        return counts.Any(count => count > 0);
    }

    /// <summary>
    /// Builds the backup and hands it to the browser as a download, named with the prefix and today's date. What goes in it
    /// follows the choices on the backup page (<see cref="BackupOptions"/>), which are kept on the device. A collection with
    /// more photos than <see cref="BackupParts.MaxPartBytes"/> is saved as several ZIP files, each a whole backup.
    /// </summary>
    /// <param name="allowSmall">False to include full size images even when the small option is set.</param>
    public async Task<BackupExport> ExportAsync(string filePrefix = "stikling-backup", bool allowSmall = true)
    {
        await using var destination = await folder.OpenAsync();
        return await ExportAsync(filePrefix, allowSmall, destination, safetyCopy: null);
    }

    private async Task<BackupExport> ExportAsync(string filePrefix, bool allowSmall, BackupFolder.Destination? destination,
        (BackupData Data, IndexedDb.RestoreSnapshot Snapshot)? safetyCopy)
    {
        var folderFailed = destination is { Writable: false };
        // The extra pages embed every cover as text. A safety copy only needs the records
        // and original files, and the ZIP being restored is already in memory.
        var options = safetyCopy is null ? await files.GetBackupOptionsAsync() : new BackupOptions(Readable: false);
        var small = options.Small && allowSmall;
        var savedInFolder = false;
        string? firstFile = null;

        // Deleted items travel too, so a restore doesn't bring back what was deleted elsewhere
        var data = safetyCopy?.Data ?? await ReadSnapshotAsync(db);
        var expected = safetyCopy is null ? null : JsonSerializer.SerializeToUtf8Bytes(data, Json);

        var culture = CultureInfo.CurrentUICulture;
        var places = new Places(data.Places);
        var plan = safetyCopy is { } copy
            ? SafetyParts(data, await copy.Snapshot.MediaSizesAsync())
            : small
                ? BackupParts.Plan(data, places, SmallPartBytes, _ => SmallPhotoBytes, culture)
                : BackupParts.Plan(data, places, culture: culture);
        var covers = options.Readable ? await ThumbnailUrisAsync(ReadableIndex.CoverPhotoIds(data).Values) : new Dictionary<Guid, string>();
        var today = time.Today();
        var missingPhotos = 0;
        var missingFiles = 0;

        foreach (var part in plan.Parts)
        {
            using var buffer = new MemoryStream();
            using (var zip = new ZipArchive(buffer, ZipArchiveMode.Create, leaveOpen: true))
            {
                if (expected is null)
                    await BackupZip.WriteDataAsync(zip, data);
                else
                {
                    await using var entry = zip.CreateEntry(DataFile, CompressionLevel.SmallestSize).Open();
                    await entry.WriteAsync(expected);
                }

                var partPhotoIds = new List<Guid>();
                foreach (var photo in data.Photos.Where(p => !p.IsDeleted && part.PhotoIds.Contains(p.Id)))
                {
                    // Only photos of plants and cuttings are shown in the readable file
                    if (photo.SubjectType is SubjectType.Plant or SubjectType.Propagation)
                        partPhotoIds.Add(photo.Id);
                    if (small)
                    {
                        if (!await AddOrFetchPhotoAsync(zip, photo.Id, PhotoSize.Thumbnail))
                            missingPhotos++;
                        continue;
                    }

                    var full = await AddOrFetchPhotoAsync(zip, photo.Id, PhotoSize.Full, safetyCopy?.Snapshot);
                    var thumbnail = await AddOrFetchPhotoAsync(zip, photo.Id, PhotoSize.Thumbnail, safetyCopy?.Snapshot);
                    if (!full || !thumbnail)
                        missingPhotos++;
                }

                foreach (var file in data.Files.Where(f => !f.IsDeleted && part.FileIds.Contains(f.Id)))
                {
                    // A file added on another device only has its bytes here once it has been opened. One that
                    // still can't be had is left out, and the record stays in data.json.
                    if (!await AddFileAsync(zip, file.Id, safetyCopy?.Snapshot))
                        missingFiles++;
                }

                if (options.Readable)
                {
                    // The readable file is opened on its own on a phone, so its pictures are inside it
                    var images = new Dictionary<Guid, string>(covers);
                    foreach (var (id, uri) in await ThumbnailUrisAsync(partPhotoIds.Where(id => !covers.ContainsKey(id))))
                        images[id] = uri;

                    var pageOptions = new ReadableOptions
                    {
                        Label = Labels.For,
                        EnglishLabel = Labels.English,
                        PropagationLabel = Labels.For,
                        Date = Labels.Date,
                        LooseDate = Labels.Date,
                        Zone = time.LocalTimeZone,
                        Culture = culture,
                        Today = today,
                        SmallPhotos = small
                    };
                    foreach (var page in ReadablePages.Build(data, places, pageOptions, plan, part.Number, images))
                    {
                        await using var entry = zip.CreateEntry(page.Path, CompressionLevel.Optimal).Open();
                        // Written through a StreamWriter, so the page isn't held as text and as bytes at once
                        await using (var writer = new StreamWriter(entry, new UTF8Encoding(false)))
                            await writer.WriteAsync(page.Content);
                    }
                }
            }

            if (safetyCopy is { } safety)
            {
                await VerifySafetyPartAsync(buffer, expected!, part);
                await safety.Snapshot.EnsureCurrentAsync();
            }

            var fileName = BackupParts.FileName(filePrefix, today, part.Number, plan.Count, small);
            if (!folderFailed && destination is not null)
            {
                var bytes = buffer.ToArray();
                if (await destination.WriteAsync(fileName, bytes) is { } writtenAs)
                {
                    if (expected is not null && !await destination.MatchesAsync(writtenAs, bytes))
                        throw new IncompleteSafetyCopyException();
                    firstFile ??= writtenAs;
                    savedInFolder = true;
                    continue;
                }

                // The folder was removed or the browser said no, so this part and the rest are downloaded
                folderFailed = true;
            }
            firstFile ??= fileName;
            if (folderFailed && safetyCopy is { } fallback)
                await fallback.Snapshot.EnsureCurrentAsync();
            // The buffer is streamed to the browser, so the whole part isn't copied as one block of bytes
            buffer.Position = 0;
            await files.DownloadAsync(fileName, buffer);
        }

        // A backup without the full size photos can't bring them back, and one that couldn't include every photo
        // or file isn't complete either, so neither counts as the last one
        if (!small && missingPhotos == 0 && missingFiles == 0)
        {
            if (safetyCopy is { } saved)
                await saved.Snapshot.EnsureCurrentAsync();
            await files.SetLastBackupAsync(today, collections.OpenId);
        }

        return new BackupExport(data.Counts, plan.Count, small, savedInFolder ? destination?.Name : null,
            folderFailed, firstFile, missingPhotos, missingFiles);
    }

    private async Task<BackupData> ReadSnapshotAsync(IRecordSource source)
    {
        var data = new BackupData { ExportedAt = time.GetUtcNow() };
        foreach (var list in BackupData.Lists)
            await list.ExportAsync(data, source);
        return data;
    }

    // A safety copy has no readable pages to keep together. Split even a single
    // plant across ZIPs, using the sizes on this device. For missing media,
    // reserve the most the server accepts in case it can be fetched.
    private static BackupPlan SafetyParts(BackupData data, Dictionary<string, long> sizes)
    {
        var parts = new List<BackupPart>();
        var photos = new HashSet<Guid>();
        var files = new HashSet<Guid>();
        long bytes = 0;
        void Close()
        {
            parts.Add(new BackupPart(parts.Count + 1, new HashSet<Guid>(), new HashSet<Guid>(), photos, files));
            photos = [];
            files = [];
            bytes = 0;
        }

        void Reserve(long length)
        {
            // Include room for entry names and the ZIP directory even for tiny files.
            length += 1024;
            if (bytes > 0 && bytes + length > BackupParts.MaxPartBytes)
                Close();
            bytes += length;
        }

        foreach (var photo in data.Photos.Where(p => !p.IsDeleted))
        {
            Reserve(sizes.GetValueOrDefault($"photoBlobs/{photo.Id}", PhotoRules.MaxImageBytes)
                + sizes.GetValueOrDefault($"photoBlobs/{photo.Id}:thumb", PhotoRules.MaxImageBytes));
            photos.Add(photo.Id);
        }
        foreach (var file in data.Files.Where(f => !f.IsDeleted))
        {
            Reserve(sizes.GetValueOrDefault($"fileBlobs/{file.Id}", FileRules.MaxFileBytes));
            files.Add(file.Id);
        }
        Close();
        return new BackupPlan(parts);
    }

    /// <summary>Checks the records and every image and attachment assigned to this ZIP.</summary>
    public static async Task VerifySafetyPartAsync(Stream stream, byte[] expected, BackupPart part)
    {
        if (stream.Length > MaxRestoreBytes || expected.Length > DataMaxBytes)
            throw new IncompleteSafetyCopyException(tooLarge: true);
        stream.Position = 0;
        using var zip = new ZipArchive(stream, ZipArchiveMode.Read, leaveOpen: true);
        if (zip.GetEntry(DataFile) is not { } entry || entry.Length != expected.Length)
            throw new IncompleteSafetyCopyException();
        await using (var saved = entry.Open())
        {
            var chunk = new byte[64 * 1024];
            var offset = 0;
            int read;
            while ((read = await saved.ReadAsync(chunk)) > 0)
            {
                if (read > expected.Length - offset || !chunk.AsSpan(0, read).SequenceEqual(expected.AsSpan(offset, read)))
                    throw new IncompleteSafetyCopyException();
                offset += read;
            }
            if (offset != expected.Length)
                throw new IncompleteSafetyCopyException();
        }

        var media = new RestoreMedia(zip);
        foreach (var id in part.PhotoIds)
            if (media.Read(id, "full") is null || media.Read(id, "thumbnail") is null)
                throw new IncompleteSafetyCopyException();
        foreach (var id in part.FileIds)
            if (media.Read(id, "file") is null)
                throw new IncompleteSafetyCopyException();
        stream.Position = 0;
    }

    // What a thumbnail is counted as when working out the parts of a backup that only has those
    private const long SmallPhotoBytes = 40_000;

    // The part limit for a backup with only thumbnails. Every thumbnail in a part is also inline in its readable
    // file as base64 text, held several times over while the file is written (the strings, the page, its bytes),
    // so a part of thumbnails costs many times its size in memory where full size photos don't.
    private const long SmallPartBytes = 75_000_000;

    // Thumbnails as data addresses for the readable file. A photo without a thumbnail on this device is left out.
    private async Task<Dictionary<Guid, string>> ThumbnailUrisAsync(IEnumerable<Guid> photoIds)
    {
        var result = new Dictionary<Guid, string>();
        foreach (var id in photoIds.Distinct())
        {
            if (await ReadOrFetchPhotoAsync(id, PhotoSize.Thumbnail) is not { } bytes || PhotoRules.FormatOf(bytes) is not { } format)
                continue;
            result[id] = $"data:{format.ContentType};base64,{Convert.ToBase64String(bytes)}";
        }
        return result;
    }

    /// <summary>
    /// Downloads every photo, full size, in a ZIP with a folder for each plant, propagation and pot.
    /// It is for looking through outside the app, so it is not a backup and doesn't count as one.
    /// </summary>
    public async Task<PhotoFolderSummary> DownloadPhotoFoldersAsync(PhotoFolderOptions options, IProgress<(int Done, int Total)>? progress = null)
    {
        var plan = PhotoFolders.Plan(
            await db.GetAllAsync(RecordKinds.Plants), await db.GetAllAsync(RecordKinds.Propagations),
            await db.GetAllAsync(RecordKinds.Pots), await db.GetAllAsync(RecordKinds.Photos), options, time.LocalTimeZone,
            new Stikling.Core.Rooms.Places(await db.GetAllAsync(RecordKinds.Places)));

        if (plan.Count == 0)
            return new PhotoFolderSummary(0, 0);

        var added = 0;
        var skipped = 0;
        progress?.Report((0, plan.Count));

        // A large collection is split into several ZIPs, so no single one is too big to hold in memory
        var parts = (plan.Count + PhotosPerZip - 1) / PhotosPerZip;
        var done = 0;
        for (var part = 0; part < parts; part++)
        {
            using var buffer = new MemoryStream();
            using (var zip = new ZipArchive(buffer, ZipArchiveMode.Create, leaveOpen: true))
            {
                foreach (var (photoId, path) in plan.Skip(part * PhotosPerZip).Take(PhotosPerZip))
                {
                    var bytes = await ReadOrFetchPhotoAsync(photoId, PhotoSize.Full);

                    // The format is only known from the bytes, since photos are WebP or JPEG
                    if (bytes is not null && PhotoRules.FormatOf(bytes) is { } format)
                    {
                        await using var entry = zip.CreateEntry($"{path}.{format.Extension}", CompressionLevel.NoCompression).Open();
                        await entry.WriteAsync(bytes);
                        added++;
                    }
                    else
                    {
                        skipped++;
                    }
                    progress?.Report((++done, plan.Count));
                }
            }

            var date = time.Today();
            var fileName = parts > 1
                ? $"stikling-photos-{date:yyyy-MM-dd}-{part + 1}-of-{parts}.zip"
                : $"stikling-photos-{date:yyyy-MM-dd}.zip";
            buffer.Position = 0;
            await files.DownloadAsync(fileName, buffer);
        }
        return new PhotoFolderSummary(added, skipped);
    }

    // How many photos go into one ZIP of the photo folders download
    private const int PhotosPerZip = 500;

    /// <summary>Reads a backup without changing anything, so it can be described before restoring.</summary>
    public static async Task<BackupData> ReadAsync(Stream zipStream)
    {
        using var zip = new ZipArchive(zipStream, ZipArchiveMode.Read, leaveOpen: true);
        return await ReadAsync(zip);
    }

    private static async Task<BackupData> ReadAsync(ZipArchive zip)
    {
        var entry = zip.GetEntry(DataFile)
            ?? throw new InvalidOperationException("This doesn't look like a Stikling backup: data.json is missing.");

        var bytes = await ReadEntryAsync(entry, DataMaxBytes);
        // Some ZIP tools write a UTF-8 byte order mark, which the JSON reader refuses
        if (bytes.Length >= 3 && bytes[0] == 0xEF && bytes[1] == 0xBB && bytes[2] == 0xBF)
            bytes = bytes[3..];
        var data = JsonSerializer.Deserialize<BackupData>(bytes, Json)
            ?? throw new InvalidOperationException("The backup is empty.");

        if (!string.Equals(data.App, "Stikling", StringComparison.Ordinal))
            throw new InvalidOperationException("This doesn't look like a Stikling backup.");

        if (data.Version < 1)
            throw new InvalidOperationException("This doesn't look like a Stikling backup: the version is missing.");

        if (data.Version > BackupData.CurrentVersion)
            throw new InvalidOperationException("This backup was made with a newer version of Stikling. Update the app and try again.");

        foreach (var list in BackupData.Lists)
        {
            var records = list.ListOrNull(data)
                ?? throw new InvalidOperationException("The backup is missing one of its lists.");
            foreach (var record in records)
                if (record is null || record.Id == Guid.Empty)
                    throw new InvalidOperationException("The backup holds a record without an id.");
        }

        return data;
    }

    /// <summary>True when the backup has any full size photos, false for one saved with the thumbnails only.</summary>
    public static bool HasFullSizePhotos(Stream zipStream)
    {
        using var zip = new ZipArchive(zipStream, ZipArchiveMode.Read, leaveOpen: true);
        return zip.Entries.Any(e =>
            e.FullName.StartsWith("photos/", StringComparison.Ordinal) && !e.FullName.Contains("-small", StringComparison.Ordinal));
    }

    // Read caps, so a damaged or hostile ZIP can't make the device read hundreds of MB into memory at once
    private const long DataMaxBytes = 100L * 1024 * 1024;

    public async Task<RestoreTarget> ChooseRestoreTargetAsync()
    {
        var session = await db.RestoreSessionAsync();
        var access = await collections.GetAccessAsync();
        if (!access.CanEdit)
            throw new RestoreSourceChangedException();
        return new RestoreTarget(collections.OpenId, access, session);
    }

    /// <summary>
    /// Restore against one fresh snapshot, also when the person explicitly skips the safety copy.
    /// The callback tells the page when the safety copy is finished and the restore can start.
    /// </summary>
    public async Task<ImportSummary> ImportAsync(Stream zipStream, bool saveFirst, Action<BackupExport?>? ready = null,
        RestoreTarget? target = null)
    {
        target ??= await ChooseRestoreTargetAsync();
        // Ask while the tap still counts. The snapshot decides whether a copy is needed.
        await using var destination = saveFirst && await HasAnythingToSaveAsync() ? await folder.OpenAsync() : null;
        using var zip = new ZipArchive(zipStream, ZipArchiveMode.Read, leaveOpen: true);
        var data = await ReadAsync(zip);
        var photoIds = BackupMerge.Newest(data.Photos).Where(p => !p.IsDeleted).Select(p => p.Id).ToArray();
        var fileIds = BackupMerge.Newest(data.Files).Where(f => !f.IsDeleted).Select(f => f.Id).ToArray();
        var media = new RestoreMedia(zip);
        media.CheckLengths(photoIds, fileIds);

        await using var snapshot = await db.SnapshotAsync(target, saveFirst);
        var existing = await ReadSnapshotAsync(snapshot);
        BackupExport? saved = null;
        if (saveFirst && BackupData.Lists.Any(list => list.Kind.IsContent && list.ListOrNull(existing)!.Count > 0))
        {
            try
            {
                if (BackupData.Lists.Any(list => list.ListOrNull(existing)!.Any(record => record.Id == Guid.Empty)))
                    throw new IncompleteSafetyCopyException();
                saved = await ExportAsync("stikling-before-restore", allowSmall: false, destination, safetyCopy: (existing, snapshot));
            }
            catch (Exception error) when (error is not (IncompleteSafetyCopyException or RestoreSourceChangedException))
            {
                throw new IncompleteSafetyCopyException(error);
            }
        }
        ready?.Invoke(saved);

        var counts = new MergeCounts();
        var now = time.GetUtcNow();
        var changes = new Dictionary<string, List<JsonElement>>(StringComparer.Ordinal);
        foreach (var list in BackupData.RestoreOrder)
        {
            var restore = list.Prepare(data, existing, now);
            counts += restore.Counts;
            if (restore.RecordsToSave.Count > 0)
                changes.Add(list.Kind.Name, restore.RecordsToSave.Select(record =>
                    JsonSerializer.SerializeToElement(record, record.GetType(), Json)).ToList());
        }

        // Downloading missing media or writing to a folder can stall. Only pause
        // sync for the final comparison and write.
        try
        {
            await sync.PauseAsync();
            var access = await collections.GetAccessAsync();
            if (!access.CanEdit || access != target.Access || collections.OpenId != target.DatabaseId)
                throw new RestoreSourceChangedException();
            var restored = await db.CommitRestoreAsync(snapshot, changes, photoIds, fileIds, media);
            Restored?.Invoke();
            return new ImportSummary(counts.Added, counts.Updated, counts.BroughtBack, counts.Skipped, restored.Photos, restored.Files);
        }
        finally
        {
            sync.Resume();
        }
    }

    /// <summary>
    /// The image, from the server when it isn't here or can't be read. On a synced device, a photo from another
    /// device only has its full size here once opened, and one that is damaged here may be whole on the server.
    /// </summary>
    private async Task<byte[]?> ReadOrFetchPhotoAsync(Guid id, PhotoSize size, IndexedDb.RestoreSnapshot? safetyCopy = null)
    {
        var bytes = await photos.GetBytesAsync(id, size == PhotoSize.Thumbnail);
        if (bytes is not null && PhotoRules.FormatOf(bytes) is not null)
            return bytes;
        if (safetyCopy is not null)
            return await sync.ReadBackupMediaAsync(safetyCopy, id, size);
        return await sync.FetchPhotoAsync(id, size) ? await photos.GetBytesAsync(id, size == PhotoSize.Thumbnail) : null;
    }

    /// <summary>Adds the image and returns true, or false when it can't be had or can't be read as an image.</summary>
    private async Task<bool> AddOrFetchPhotoAsync(ZipArchive zip, Guid id, PhotoSize size, IndexedDb.RestoreSnapshot? safetyCopy = null) =>
        await ReadOrFetchPhotoAsync(id, size, safetyCopy) is { } bytes
            && await BackupZip.AddPhotoAsync(zip, id, size == PhotoSize.Thumbnail, bytes) is not null;

    /// <summary>Adds the file and returns true, or false when its bytes aren't on this device or can't be read.</summary>
    private async Task<bool> AddFileAsync(ZipArchive zip, Guid id, IndexedDb.RestoreSnapshot? safetyCopy)
    {
        var bytes = await attachments.GetBytesAsync(id);
        if (bytes is null || FileRules.FormatOf(bytes) is null)
            bytes = safetyCopy is not null ? await sync.ReadBackupMediaAsync(safetyCopy, id, null)
                : await sync.FetchFileAsync(id) ? await attachments.GetBytesAsync(id) : null;
        return bytes is not null && await BackupZip.AddFileAsync(zip, id, bytes) is not null;
    }

    // Reads at most maxBytes of the entry, so a ZIP that claims to be small but isn't can't fill the memory
    private static async Task<byte[]> ReadEntryAsync(ZipArchiveEntry entry, long maxBytes)
    {
        await using var stream = entry.Open();
        using var buffer = new MemoryStream();
        var chunk = new byte[64 * 1024];
        long total = 0;
        int read;
        while ((read = await stream.ReadAsync(chunk)) > 0)
        {
            total += read;
            if (total > maxBytes)
                throw new InvalidOperationException($"The backup holds something too big to restore: {entry.FullName}.");
            await buffer.WriteAsync(chunk.AsMemory(0, read));
        }
        return buffer.ToArray();
    }
}
