using System.IO.Compression;
using Microsoft.JSInterop;
using Stikling.Core.Backup;
using Stikling.Core.Sync;

namespace Stikling.Web.Services;

/// <summary>Reads one missing image or attachment on demand while IndexedDB holds the write transaction.</summary>
public sealed class RestoreMedia(ZipArchive zip)
{
    public sealed record Entry(byte[] Bytes, string ContentType);

    internal const long PhotoMaxBytes = 32L * 1024 * 1024;
    internal const long FileMaxBytes = FileRules.MaxFileBytes + 1024L * 1024;

    private ZipArchiveEntry? Find(Guid id, string size)
    {
        if (size == "file")
            return zip.GetEntry(BackupZip.FilePath(id, ImageFormat.Pdf.Extension))
                ?? zip.GetEntry(BackupZip.FilePath(id, ImageFormat.WebP.Extension))
                ?? zip.GetEntry(BackupZip.FilePath(id, ImageFormat.Jpeg.Extension));

        var thumbnail = size == "thumbnail";
        return zip.GetEntry(BackupZip.PhotoPath(id, thumbnail, ImageFormat.WebP.Extension))
            ?? zip.GetEntry(BackupZip.PhotoPath(id, thumbnail, ImageFormat.Jpeg.Extension));
    }

    private static void CheckLength(ZipArchiveEntry? entry, string size)
    {
        if (entry is not null && entry.Length > (size == "file" ? FileMaxBytes : PhotoMaxBytes))
            throw new InvalidOperationException($"The backup holds something too big to restore: {entry.FullName}.");
    }

    // Reject oversized entries before starting a restore, without unpacking them twice.
    internal void CheckLengths(Guid[] photos, Guid[] files)
    {
        foreach (var id in photos)
        {
            CheckLength(Find(id, "full"), "full");
            CheckLength(Find(id, "thumbnail"), "thumbnail");
        }
        foreach (var id in files)
            CheckLength(Find(id, "file"), "file");
    }

    // A JS request handler must issue its next IndexedDB request before returning. The ZIP is
    // already in memory, so the callback can read synchronously without waiting for any I/O.
    [JSInvokable]
    public Entry? Read(Guid id, string size)
    {
        if (Find(id, size) is not { } entry)
            return null;

        CheckLength(entry, size);
        var bytes = new byte[entry.Length];
        using var stream = entry.Open();
        stream.ReadExactly(bytes);
        if (stream.ReadByte() != -1)
            throw new InvalidDataException("The ZIP entry is longer than its stated size.");
        var format = size == "file" ? FileRules.FormatOf(bytes) : PhotoRules.FormatOf(bytes);
        return format is null ? null : new Entry(bytes, format.ContentType);
    }
}
