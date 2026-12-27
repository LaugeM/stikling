using System.IO.Compression;
using System.Text.Json;
using Stikling.Core.Models.Json;
using Stikling.Core.Sync;

namespace Stikling.Core.Backup;

/// <summary>
/// The names and contents of the entries in a backup ZIP. data.json holds the records, a photo's
/// images are under <c>photos/</c> as <c>{id}.webp</c> and <c>{id}-small.webp</c> (or <c>.jpg</c>,
/// whichever each was saved as), and attached files are under <c>files/</c> as <c>{id}.pdf</c>,
/// <c>.webp</c> or <c>.jpg</c>. The Android app writes and reads the same names.
/// </summary>
public static class BackupZip
{
    public const string DataFile = "data.json";

    /// <summary>How data.json is written and read.</summary>
    public static JsonSerializerOptions Json { get; } =
        StoredJson.WithoutNulls(new(JsonSerializerDefaults.Web) { WriteIndented = false });

    public static string PhotoPath(Guid id, bool thumbnail, string extension) =>
        thumbnail ? $"photos/{id}-small.{extension}" : $"photos/{id}.{extension}";

    public static string FilePath(Guid id, string extension) => $"files/{id}.{extension}";

    /// <summary>Writes data.json as the first entry.</summary>
    public static async Task WriteDataAsync(ZipArchive zip, BackupData data)
    {
        await using var entry = zip.CreateEntry(DataFile, CompressionLevel.SmallestSize).Open();
        await JsonSerializer.SerializeAsync(entry, data, Json);
    }

    /// <summary>
    /// Adds one of a photo's images and returns its path, with the extension its bytes call for. Returns null and
    /// adds nothing when the bytes aren't an image the app can read, since a restore would leave them out.
    /// </summary>
    public static async Task<string?> AddPhotoAsync(ZipArchive zip, Guid id, bool thumbnail, byte[] bytes)
    {
        if (PhotoRules.FormatOf(bytes) is not { } format)
            return null;

        // WebP and JPEG data is already compressed; packing it again only costs time
        var path = PhotoPath(id, thumbnail, format.Extension);
        await using var entry = zip.CreateEntry(path, CompressionLevel.NoCompression).Open();
        await entry.WriteAsync(bytes);
        return path;
    }

    /// <summary>
    /// Adds an attached file's bytes and returns its path, or returns null and adds nothing when they are neither a
    /// PDF nor an image the app can read.
    /// </summary>
    public static async Task<string?> AddFileAsync(ZipArchive zip, Guid id, byte[] bytes)
    {
        if (FileRules.FormatOf(bytes) is not { } format)
            return null;

        // PDFs and images are already compressed
        var path = FilePath(id, format.Extension);
        await using var entry = zip.CreateEntry(path, CompressionLevel.NoCompression).Open();
        await entry.WriteAsync(bytes);
        return path;
    }
}
