using System.IO.Compression;
using System.Text;

using Stikling.Core.Backup;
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
}
