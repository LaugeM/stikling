using System.Globalization;
using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Sync;

namespace Stikling.Web.Services;

/// <summary>What a restore did, for the line shown afterwards.</summary>
/// <param name="BroughtBack">Things deleted on this device that the backup still had.</param>
/// <param name="Photos">Images put back because they were missing here.</param>
public sealed record ImportSummary(int Added, int Updated, int BroughtBack, int Kept, int Photos)
{
    /// <summary>True when any records changed. Photos alone can come back without one.</summary>
    public bool ChangedRecords => Added > 0 || Updated > 0 || BroughtBack > 0;
}

/// <summary>What a backup made: what it holds, how many ZIP files it was split into, and whether it was made without the full size photos.</summary>
/// <param name="Folder">The name of the folder the backup was saved in, or null when it was downloaded.</param>
/// <param name="FirstFile">The name the first file was saved or downloaded as, which is what the folder gave it when an old one was already there.</param>
/// <param name="FolderFailed">True when a folder is set but couldn't be written to, so the backup was downloaded instead.</param>
/// <param name="MissingPhotos">Photos whose images weren't on this device, so they aren't in the backup.</param>
/// <param name="MissingFiles">Attached files whose bytes weren't on this device, so they aren't in the backup.</param>
public sealed record BackupExport(BackupCounts Counts, int Parts, bool Small, string? Folder = null, bool FolderFailed = false, string? FirstFile = null, int MissingPhotos = 0, int MissingFiles = 0)
{
    internal BackupData? SourceSnapshot { get; init; }
}

public sealed class IncompleteSafetyCopyException() : InvalidOperationException
{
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
    /// <param name="allowSmall">False for a backup that is a safety net, like the one before a restore, which is always whole.</param>
    public async Task<BackupExport> ExportAsync(string filePrefix = "stikling-backup", bool allowSmall = true)
    {
        // Before anything slow: the browser only gives the permission to write to the folder back on a tap, and the
        // tap stops counting after a few seconds, which building the ZIP takes longer than
        var useFolder = false;
        var folderFailed = false;
        if (await folder.GetNameAsync() is not null)
        {
            useFolder = await folder.RequestPermissionAsync();
            folderFailed = !useFolder;
        }

        var options = await files.GetBackupOptionsAsync();
        var small = options.Small && allowSmall;
        var savedInFolder = false;
        string? firstFile = null;

        // Deleted items travel too, so a restore doesn't bring back what was deleted elsewhere
        var data = await ReadSnapshotAsync();

        var culture = CultureInfo.CurrentUICulture;
        var places = new Places(data.Places);
        var plan = small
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
                await BackupZip.WriteDataAsync(zip, data);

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

                    var full = await AddOrFetchPhotoAsync(zip, photo.Id, PhotoSize.Full);
                    var thumbnail = await AddOrFetchPhotoAsync(zip, photo.Id, PhotoSize.Thumbnail);
                    if (!full || !thumbnail)
                        missingPhotos++;
                }

                foreach (var file in data.Files.Where(f => !f.IsDeleted && part.FileIds.Contains(f.Id)))
                {
                    // A file added on another device only has its bytes here once it has been opened. One that
                    // still can't be had is left out, and the record stays in data.json.
                    if (!await AddFileAsync(zip, file.Id)
                        && !(await sync.FetchFileAsync(file.Id) && await AddFileAsync(zip, file.Id)))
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

            if (!allowSmall)
                await VerifySafetyPartAsync(buffer, data, part);

            var fileName = BackupParts.FileName(filePrefix, today, part.Number, plan.Count, small);
            if (useFolder)
            {
                var bytes = buffer.ToArray();
                if (await folder.WriteAsync(fileName, bytes) is { } writtenAs)
                {
                    if (!allowSmall && !await folder.MatchesAsync(writtenAs, bytes))
                        throw new IncompleteSafetyCopyException();
                    firstFile ??= writtenAs;
                    savedInFolder = true;
                    continue;
                }

                // The folder was removed or the browser said no, so this part and the rest are downloaded
                useFolder = false;
                folderFailed = true;
            }
            firstFile ??= fileName;
            // The buffer is streamed to the browser, so the whole part isn't copied as one block of bytes
            buffer.Position = 0;
            await files.DownloadAsync(fileName, buffer);
        }

        // A backup without the full size photos can't bring them back, and one that couldn't include every photo
        // or file isn't complete either, so neither counts as the last one
        if (!small && missingPhotos == 0 && missingFiles == 0)
            await files.SetLastBackupAsync(today, collections.OpenId);

        if (!allowSmall && (missingPhotos > 0 || missingFiles > 0))
            throw new IncompleteSafetyCopyException();

        return new BackupExport(data.Counts, plan.Count, small, savedInFolder ? await folder.GetNameAsync() : null, folderFailed, firstFile, missingPhotos, missingFiles)
        {
            SourceSnapshot = allowSmall ? null : data
        };
    }

    internal async Task<BackupData> ReadSnapshotAsync()
    {
        var data = new BackupData { ExportedAt = time.GetUtcNow() };
        foreach (var list in BackupData.Lists)
            await list.ExportAsync(data, db);
        return data;
    }

    /// <summary>Checks that a ZIP part can be read and contains the expected records and media.</summary>
    public static async Task VerifySafetyPartAsync(Stream stream, BackupData expected, BackupPart part)
    {
        stream.Position = 0;
        using var zip = new ZipArchive(stream, ZipArchiveMode.Read, leaveOpen: true);
        if (zip.GetEntry(DataFile) is not { } entry)
            throw new IncompleteSafetyCopyException();
        var savedData = await ReadEntryAsync(entry, DataMaxBytes);
        if (!savedData.AsSpan().SequenceEqual(JsonSerializer.SerializeToUtf8Bytes(expected, Json)))
            throw new IncompleteSafetyCopyException();

        foreach (var photo in expected.Photos.Where(photo => !photo.IsDeleted && part.PhotoIds.Contains(photo.Id)))
        {
            var full = await ReadPhotoAsync(zip, photo.Id, thumbnail: false);
            if (full is null || PhotoRules.FormatOf(full) is null)
                throw new IncompleteSafetyCopyException();
            full = null;
            var thumbnail = await ReadPhotoAsync(zip, photo.Id, thumbnail: true);
            if (thumbnail is null || PhotoRules.FormatOf(thumbnail) is null)
                throw new IncompleteSafetyCopyException();
        }

        foreach (var file in expected.Files.Where(file => !file.IsDeleted && part.FileIds.Contains(file.Id)))
        {
            if (await ReadFileAsync(zip, file.Id) is not { } bytes || FileRules.FormatOf(bytes) is null)
                throw new IncompleteSafetyCopyException();
        }

        var chunk = new byte[64 * 1024];
        foreach (var archiveEntry in zip.Entries)
        {
            await using var archiveStream = archiveEntry.Open();
            while (await archiveStream.ReadAsync(chunk) > 0)
            {
            }
        }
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
    private const long PhotoMaxBytes = 32L * 1024 * 1024;
    private const long FileMaxBytes = FileRules.MaxFileBytes + 1024L * 1024;

    /// <summary>
    /// Restores a backup. Anything already here is kept unless the backup has a newer version
    /// of it, so restoring onto a device that has been used since doesn't lose anything.
    /// Things deleted here since the backup was made come back.
    /// </summary>
    public async Task<ImportSummary> ImportAsync(Stream zipStream, BackupData? safetySnapshot = null)
    {
        using var zip = new ZipArchive(zipStream, ZipArchiveMode.Read, leaveOpen: true);
        var data = await ReadAsync(zip);
        // Before anything is written, so one oversized entry can't leave half a restore behind
        await CheckEntrySizesAsync(zip, data);

        // Sync is paused while the restore writes, so the two never write the same records at once
        try
        {
            await sync.PauseAsync();
            return await ImportCoreAsync(zip, data, safetySnapshot);
        }
        finally
        {
            sync.Resume();
        }
    }

    // Every photo and file the restore could read is checked against its cap. The size the ZIP gives
    // for an entry can't be trusted to be too small, so an entry that claims to fit is also read
    // through, without keeping it
    internal static async Task CheckEntrySizesAsync(ZipArchive zip, BackupData data)
    {
        foreach (var photo in BackupMerge.Newest(data.Photos).Where(p => !p.IsDeleted))
        {
            foreach (var thumbnail in new[] { false, true })
            {
                await CheckEntrySizeAsync(zip, PhotoPath(photo.Id, thumbnail, ImageFormat.WebP.Extension), PhotoMaxBytes);
                await CheckEntrySizeAsync(zip, PhotoPath(photo.Id, thumbnail, ImageFormat.Jpeg.Extension), PhotoMaxBytes);
            }
        }

        foreach (var file in BackupMerge.Newest(data.Files).Where(f => !f.IsDeleted))
        {
            await CheckEntrySizeAsync(zip, FilePath(file.Id, ImageFormat.Pdf.Extension), FileMaxBytes);
            await CheckEntrySizeAsync(zip, FilePath(file.Id, ImageFormat.WebP.Extension), FileMaxBytes);
            await CheckEntrySizeAsync(zip, FilePath(file.Id, ImageFormat.Jpeg.Extension), FileMaxBytes);
        }
    }

    private static async Task CheckEntrySizeAsync(ZipArchive zip, string path, long maxBytes)
    {
        if (zip.GetEntry(path) is not { } entry)
            return;
        if (entry.Length > maxBytes)
            throw TooBig(entry);

        await using var stream = entry.Open();
        var chunk = new byte[64 * 1024];
        long total = 0;
        int read;
        while ((read = await stream.ReadAsync(chunk)) > 0)
        {
            total += read;
            if (total > maxBytes)
                throw TooBig(entry);
        }
    }

    private static InvalidOperationException TooBig(ZipArchiveEntry entry) =>
        new($"The backup holds something too big to restore: {entry.FullName}.");

    private async Task<ImportSummary> ImportCoreAsync(ZipArchive zip, BackupData data, BackupData? safetySnapshot)
    {
        var counts = new MergeCounts();
        var now = time.GetUtcNow();
        // A later store may be unreadable. Keep only the planned writes, in restore order,
        // so we can stop before the first write without reading the whole device twice.
        var pending = new List<PreparedRestore>();
        foreach (var list in BackupData.RestoreOrder)
        {
            var restore = await list.PrepareAsync(data, db, now);
            pending.Add(restore);
            counts += restore.Counts;
        }
        if (safetySnapshot is null)
        {
            foreach (var restore in pending)
                await restore.SaveAsync();
        }
        else
        {
            var expected = BackupData.Lists.ToDictionary(
                list => list.Kind.Name,
                list => list.ListOrNull(safetySnapshot)!.Select(ToElement).ToList(),
                StringComparer.Ordinal);
            var changes = BackupData.RestoreOrder
                .Zip(pending)
                .Where(pair => pair.Second.RecordsToSave is { Count: > 0 })
                .ToDictionary(
                    pair => pair.First.Kind.Name,
                    pair => pair.Second.RecordsToSave!.Select(ToElement).ToList(),
                    StringComparer.Ordinal);
            await db.CommitRestoreAsync(expected, changes);
        }

        // A delete carried over from the backup keeps its image like any other deleted photo: it is freed by the
        // start-up sweep (FreeOldDeletedAsync) once DeletedAt is more than 30 days old, so it can be put back until then

        // Every photo in the backup gets its image back when it's missing here, not only the ones
        // saved just now. A restore that stopped halfway, e.g. when storage ran out, has already
        // saved the photo details, so restoring again would otherwise leave those photos blank.
        // A photo the backup has is never deleted here after the merge, since it comes back.
        var restoredPhotos = 0;
        foreach (var photo in BackupMerge.Newest(data.Photos).Where(p => !p.IsDeleted))
        {
            // Each part repeats the photo records. Either size can arrive in a later part.
            var hasFull = await photos.HasBytesAsync(photo.Id);
            var (full, thumbnail) = await ReadImagesAsync(zip, photo.Id, includeFull: !hasFull);
            if (full is null && (thumbnail is null || await photos.GetBytesAsync(photo.Id, thumbnail: true) is not null))
            {
                // A restored record may still have local bytes that the server dropped on deletion.
                await photos.QueueUploadAsync(photo.Id);
                continue;
            }
            await photos.PutBytesAsync(photo.Id, full, thumbnail);
            restoredPhotos++;
        }

        // Likewise for the attached files whose bytes are missing here. They are listed to be sent to the server.
        // A file the backup has is never deleted here after the merge, since it comes back.
        foreach (var file in BackupMerge.Newest(data.Files).Where(f => !f.IsDeleted))
        {
            if (await attachments.HasBytesAsync(file.Id))
            {
                // They can be left from before the file was deleted, while the server dropped its copy, so they are
                // listed like the photos
                await attachments.QueueUploadAsync(file.Id);
                continue;
            }
            if (await ReadFileAsync(zip, file.Id) is not { } bytes)
                continue;
            // Only bytes the app can read as a PDF or an image are stored, so a damaged entry isn't kept
            if (FileRules.FormatOf(bytes) is null)
                continue;
            await attachments.PutBytesAsync(file.Id, bytes);
        }

        Restored?.Invoke();
        return new ImportSummary(counts.Added, counts.Updated, counts.BroughtBack, counts.Skipped, restoredPhotos);
    }

    private static JsonElement ToElement(Entity record) =>
        JsonSerializer.SerializeToElement(record, record.GetType(), Json);

    /// <summary>
    /// The image, from the server when it isn't here or can't be read. On a synced device, a photo from another
    /// device only has its full size here once opened, and one that is damaged here may be whole on the server.
    /// </summary>
    private async Task<byte[]?> ReadOrFetchPhotoAsync(Guid id, PhotoSize size)
    {
        var bytes = await photos.GetBytesAsync(id, size == PhotoSize.Thumbnail);
        if ((bytes is null || PhotoRules.FormatOf(bytes) is null) && await sync.FetchPhotoAsync(id, size))
            bytes = await photos.GetBytesAsync(id, size == PhotoSize.Thumbnail);
        return bytes;
    }

    /// <summary>Adds the image and returns true, or false when it can't be had or can't be read as an image.</summary>
    private async Task<bool> AddOrFetchPhotoAsync(ZipArchive zip, Guid id, PhotoSize size) =>
        await ReadOrFetchPhotoAsync(id, size) is { } bytes
            && await BackupZip.AddPhotoAsync(zip, id, size == PhotoSize.Thumbnail, bytes) is not null;

    /// <summary>Adds the file and returns true, or false when its bytes aren't on this device or can't be read.</summary>
    private async Task<bool> AddFileAsync(ZipArchive zip, Guid id) =>
        await attachments.GetBytesAsync(id) is { } bytes && await BackupZip.AddFileAsync(zip, id, bytes) is not null;

    private static async Task<byte[]?> ReadFileAsync(ZipArchive zip, Guid id) =>
        await ReadEntryAsync(zip, FilePath(id, ImageFormat.Pdf.Extension), FileMaxBytes)
        ?? await ReadEntryAsync(zip, FilePath(id, ImageFormat.WebP.Extension), FileMaxBytes)
        ?? await ReadEntryAsync(zip, FilePath(id, ImageFormat.Jpeg.Extension), FileMaxBytes);

    private static string FilePath(Guid id, string extension) => BackupZip.FilePath(id, extension);

    private static async Task<byte[]?> ReadEntryAsync(ZipArchive zip, string path, long maxBytes)
    {
        if (zip.GetEntry(path) is not { } entry)
            return null;
        return await ReadEntryAsync(entry, maxBytes);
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
                throw TooBig(entry);
            await buffer.WriteAsync(chunk.AsMemory(0, read));
        }
        return buffer.ToArray();
    }

    /// <summary>
    /// The photo's images in the backup, each null when it isn't there or its bytes can't be read as an image,
    /// so a damaged entry isn't kept.
    /// </summary>
    public static async Task<(byte[]? Full, byte[]? Thumbnail)> ReadImagesAsync(ZipArchive zip, Guid id, bool includeFull = true)
    {
        var full = includeFull ? await ReadPhotoAsync(zip, id, thumbnail: false) : null;
        var thumbnail = await ReadPhotoAsync(zip, id, thumbnail: true);
        return (full is not null && PhotoRules.FormatOf(full) is not null ? full : null,
            thumbnail is not null && PhotoRules.FormatOf(thumbnail) is not null ? thumbnail : null);
    }

    /// <summary>The photo's file in the backup, whichever of the two formats it was saved as. Older backups only have .jpg.</summary>
    private static async Task<byte[]?> ReadPhotoAsync(ZipArchive zip, Guid id, bool thumbnail) =>
        await ReadEntryAsync(zip, PhotoPath(id, thumbnail, ImageFormat.WebP.Extension), PhotoMaxBytes)
        ?? await ReadEntryAsync(zip, PhotoPath(id, thumbnail, ImageFormat.Jpeg.Extension), PhotoMaxBytes);

    private static string PhotoPath(Guid id, bool thumbnail, string extension) => BackupZip.PhotoPath(id, thumbnail, extension);
}
