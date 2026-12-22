using System.IO.Compression;
using System.Text;
using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Models;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    // Not real images: the backup only checks how the bytes start. The length after RIFF is right,
    // since the Android app takes a shorter one for an image that was cut off.
    private static readonly byte[] WebPFull = [.. "RIFF\u000C\0\0\0WEBPVP8 full"u8];
    private static readonly byte[] WebPSmall = [.. "RIFF\u000D\0\0\0WEBPVP8 small"u8];
    private static readonly byte[] JpegFull = [0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3, 4];
    private static readonly byte[] JpegSmall = [0xFF, 0xD8, 0xFF, 0xE0, 5, 6];
    private static readonly byte[] Pdf = [.. "%PDF-1.4\nreceipt\n%%EOF\n"u8];

    /// <summary>
    /// backup-web.zip is a backup as the web app writes it, through <see cref="BackupZip"/>, and
    /// backup-zip.json says what it holds. Only the entries' names and contents are compared, since
    /// the ZIP's own bytes depend on the compressor and the clock.
    /// </summary>
    [Fact]
    public async Task BackupZipFile()
    {
        var plantId = Id(1);
        var webpPhotoId = Id(2);
        var jpegPhotoId = Id(3);
        var deletedPhotoId = Id(4);
        var fileId = Id(5);

        var data = new BackupData
        {
            ExportedAt = Now,
            Plants =
            [
                new Plant
                {
                    Id = plantId, Nickname = "Monstera", CreatedAt = Now, UpdatedAt = Now,
                    ExtensionData = new() { ["future"] = JsonSerializer.SerializeToElement(new { keep = true }) }
                }
            ],
            Photos =
            [
                new Photo { Id = webpPhotoId, SubjectType = SubjectType.Plant, SubjectId = plantId, TakenAt = Now, Width = 1600, Height = 1200, UpdatedAt = Now },
                new Photo { Id = jpegPhotoId, SubjectType = SubjectType.Plant, SubjectId = plantId, TakenAt = Now, Width = 800, Height = 600, UpdatedAt = Now },
                new Photo { Id = deletedPhotoId, SubjectType = SubjectType.Plant, SubjectId = plantId, TakenAt = Now, UpdatedAt = Now, DeletedAt = Now }
            ],
            Files =
            [
                new AttachedFile { Id = fileId, SubjectType = FileSubject.Plant, SubjectId = plantId, Name = "receipt.pdf", ContentType = "application/pdf", Size = Pdf.Length, AddedAt = Now, UpdatedAt = Now }
            ],
            Settings = [new UserSettings { Id = UserSettings.SettingsId, UpdatedAt = Now }]
        };

        using var buffer = new MemoryStream();
        using (var zip = new ZipArchive(buffer, ZipArchiveMode.Create, leaveOpen: true))
        {
            await BackupZip.WriteDataAsync(zip, data);
            await BackupZip.AddPhotoAsync(zip, webpPhotoId, thumbnail: false, WebPFull);
            await BackupZip.AddPhotoAsync(zip, webpPhotoId, thumbnail: true, WebPSmall);
            await BackupZip.AddPhotoAsync(zip, jpegPhotoId, thumbnail: false, JpegFull);
            await BackupZip.AddPhotoAsync(zip, jpegPhotoId, thumbnail: true, JpegSmall);
            await BackupZip.AddFileAsync(zip, fileId, Pdf);
        }

        var entries = Entries(buffer.ToArray());
        CheckZip("backup-web.zip", buffer.ToArray(), entries);

        var dataText = Encoding.UTF8.GetString(entries[BackupZip.DataFile]);
        Check("backup-zip.json", "What backup-web.zip holds, a backup written the way the web app writes one.", [
            new("web backup", new { zip = "backup-web.zip" }, new
            {
                entries = entries.Keys.ToList(),
                data = dataText,
                photos = new Dictionary<string, object>
                {
                    [webpPhotoId.ToString()] = new { full = WebPFull, thumbnail = WebPSmall },
                    [jpegPhotoId.ToString()] = new { full = JpegFull, thumbnail = JpegSmall }
                },
                files = new Dictionary<string, byte[]> { [fileId.ToString()] = Pdf },
                deletedPhotos = new[] { deletedPhotoId }
            })
        ]);
    }

    private static Dictionary<string, byte[]> Entries(byte[] zipBytes)
    {
        using var zip = new ZipArchive(new MemoryStream(zipBytes), ZipArchiveMode.Read);
        var entries = new Dictionary<string, byte[]>();
        foreach (var entry in zip.Entries)
        {
            using var stream = entry.Open();
            using var copy = new MemoryStream();
            stream.CopyTo(copy);
            entries[entry.FullName] = copy.ToArray();
        }
        return entries;
    }

    private static void CheckZip(string file, byte[] zipBytes, Dictionary<string, byte[]> entries)
    {
        var path = Path.Combine(GoldenVectorsDirectory(), file);
        if (Environment.GetEnvironmentVariable("UPDATE_GOLDEN_VECTORS") == "1")
        {
            File.WriteAllBytes(path, zipBytes);
            return;
        }

        Assert.True(File.Exists(path), $"tests/golden-vectors/{file} is missing.");
        var committed = Entries(File.ReadAllBytes(path));
        Assert.True(
            committed.Keys.SequenceEqual(entries.Keys) && committed.All(e => e.Value.AsSpan().SequenceEqual(entries[e.Key])),
            $"tests/golden-vectors/{file} is stale. Regenerate with " +
            "dotnet test tests/Stikling.Core.Tests --filter FullyQualifiedName~GoldenVectors --environment UPDATE_GOLDEN_VECTORS=1");
    }
}
