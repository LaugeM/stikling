using Stikling.Api.Auth;
using System.IO.Compression;
using System.Net.Mime;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Http.Features;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;
using Stikling.Api.Files;
using Stikling.Api.Photos;
using Stikling.Core.Sync;

namespace Stikling.Api.People;

public static class ExportEndpoints
{
    /// <summary>The largest request body taken, which is plenty for what the sign-in service has about someone.</summary>
    public const int MaxBodyBytes = 64 * 1024;

    /// <param name="Account">The person's details from the sign-in service, collected by the app.</param>
    public record ExportRequest(JsonElement? Account);

    /// <summary>How many images or files are asked for ahead of the one being written.</summary>
    public const int OpenAhead = 6;

    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web) { WriteIndented = true };

    /// <summary>
    /// <c>POST /me/export</c>: a ZIP of everything the server holds about the caller, so they can
    /// see it for themselves. It has their account, settings, collections, every record (deleted
    /// ones included) and the photo images. Nothing about other members of a shared collection is
    /// in it. The body is optional. It can hold the person's details from the sign-in service under
    /// <c>account</c>, which the server doesn't check or keep, only puts in the ZIP. The ZIP is
    /// written straight to the response, so the photos are never all in memory at once.
    /// </summary>
    public static IEndpointRouteBuilder MapExport(this IEndpointRouteBuilder app)
    {
        app.MapPost("/me/export", async (HttpContext http, CurrentPerson current, StiklingDbContext db, PhotoStorage photos, FileStorage fileStorage, TimeProvider clock) =>
        {
            if (await ReadAccountAsync(http.Request) is not { } body)
            {
                return Results.ValidationProblem(new Dictionary<string, string[]>
                {
                    ["body"] = [$"Send at most {MaxBodyBytes / 1024} KB, as JSON."],
                });
            }

            if (await current.FindAsync() is not { } person)
                return Results.NotFound();

            // ZipArchive still closes its entries with a synchronous write, which the server only
            // allows when asked. It is on for this request alone.
            if (http.Features.Get<IHttpBodyControlFeature>() is { } control)
                control.AllowSynchronousIO = true;

            var now = clock.GetUtcNow();
            http.Response.ContentType = "application/zip";
            http.Response.Headers.ContentDisposition =
                new ContentDisposition { FileName = $"stikling-data-{now:yyyy-MM-dd}.zip" }.ToString();

            await WriteZipAsync(http.Response.Body, person, body.Account, db, photos, fileStorage, now, http.RequestAborted);
            return Results.Empty;
        })
        .RequireAuthorization(ClerkAuthentication.SignedInPolicy)
        // At most a few written at once, for everyone together, since each reads a whole collection from storage
        .RequireRateLimiting(RequestLimits.ExportPolicy);

        return app;
    }

    private sealed record Body(JsonElement? Account);

    /// <summary>What the body holds, or null when it is refused for being too big or not JSON.</summary>
    private static async Task<Body?> ReadAccountAsync(HttpRequest request)
    {
        if (request.ContentLength > MaxBodyBytes)
            return null;

        using var buffer = new MemoryStream();
        var chunk = new byte[8192];
        int read;
        while ((read = await request.Body.ReadAsync(chunk)) > 0)
        {
            buffer.Write(chunk, 0, read);
            if (buffer.Length > MaxBodyBytes)
                return null;
        }

        if (buffer.Length == 0)
            return new Body(null);

        try
        {
            var parsed = JsonSerializer.Deserialize<ExportRequest>(buffer.ToArray(), Json);
            return new Body(parsed?.Account is { ValueKind: JsonValueKind.Object } account ? JsonText.Repaired(account) : null);
        }
        catch (Exception e) when (e is JsonException or InvalidOperationException)
        {
            // InvalidOperationException when bytes in a text aren't UTF-8, which is only found when it's read
            return null;
        }
    }

    private static async Task WriteZipAsync(
        Stream output, Person person, JsonElement? account, StiklingDbContext db, PhotoStorage photos, FileStorage fileStorage, DateTimeOffset now, CancellationToken cancel)
    {
        var memberships = await db.Memberships.AsNoTracking()
            .Where(m => m.PersonId == person.Id)
            .OrderBy(m => m.CreatedAt)
            .Select(m => new { m.CollectionId, m.Collection.Name, CollectionCreatedAt = m.Collection.CreatedAt, m.Role, m.ManagesPeople, IsOwner = m.Collection.OwnerPersonId == m.PersonId, m.CreatedAt })
            .ToListAsync(cancel);
        var settings = await db.PersonSettings.AsNoTracking().Where(s => s.PersonId == person.Id).SingleOrDefaultAsync(cancel);

        await using var zip = await ZipArchive.CreateAsync(output, ZipArchiveMode.Create, leaveOpen: true, entryNameEncoding: null, cancel);

        await WriteTextAsync(zip, "README.txt", Readme(now), cancel);

        if (account is { } details)
            await WriteJsonAsync(zip, "account.json", details, cancel);

        await WriteJsonAsync(zip, "person.json", new { person.Id, person.ClerkUserId, person.Name, person.CreatedAt }, cancel);

        if (settings is not null)
            await WriteRawAsync(zip, "settings.json", settings.Data, cancel);

        await WriteJsonAsync(zip, "collections.json", memberships.Select(m => new
        {
            Id = m.CollectionId,
            m.Name,
            CreatedAt = m.CollectionCreatedAt,
            Role = m.Role.ToString(),
            m.ManagesPeople,
            m.IsOwner,
            JoinedAt = m.CreatedAt,
        }), cancel);

        foreach (var collectionId in memberships.Select(m => m.CollectionId))
        {
            var kinds = await db.Records.AsNoTracking()
                .Where(r => r.CollectionId == collectionId)
                .Select(r => r.Kind)
                .Distinct()
                .OrderBy(k => k)
                .ToListAsync(cancel);

            foreach (var kind in kinds)
                await WriteRecordsAsync(zip, db, collectionId, kind, cancel);

            var images = await db.PhotoImages.AsNoTracking()
                .Where(i => i.CollectionId == collectionId)
                .OrderBy(i => i.PhotoId).ThenBy(i => i.Size)
                .ToListAsync(cancel);

            await WriteBlobsAsync(zip, images, (image, stop) => photos.OpenAsync(PhotoStorage.BlobNameOf(image), stop), ImageName, cancel);

            var storedFiles = await db.StoredFiles.AsNoTracking()
                .Where(f => f.CollectionId == collectionId)
                .OrderBy(f => f.FileId)
                .ToListAsync(cancel);

            await WriteBlobsAsync(zip, storedFiles, (file, stop) => fileStorage.OpenAsync(FileStorage.BlobNameOf(file), stop), FileName, cancel);

            // Whether the plant's or propagation's page is shared, and with what settings. The links that are on
            // now, and the ones this person turned on. A link someone else turned off before is theirs, and
            // someone who joined later never saw it
            var shares = await db.ShareLinks.AsNoTracking()
                .Where(l => l.CollectionId == collectionId && (l.TurnedOffAt == null || l.CreatedBy == person.Id))
                .OrderBy(l => l.CreatedAt)
                .ToListAsync(cancel);
            if (shares.Count > 0)
                await WriteJsonAsync(zip, $"collections/{collectionId}/shareLinks.json", shares.Select(l => new
                {
                    l.Id,
                    l.Token,
                    SubjectType = l.SubjectType.ToString(),
                    l.SubjectId,
                    l.CreatedAt,
                    l.UpdatedAt,
                    l.TurnedOffAt,
                    l.ShowNotes,
                    l.Name,
                    l.Line,
                    l.LeftOutPhotoIds,
                    l.TimeZone,
                }), cancel);

            // The invites this person made. Never the token, and never who used it, since that is someone else's.
            var invites = await db.Invites.AsNoTracking()
                .Where(i => i.CollectionId == collectionId && i.CreatedBy == person.Id)
                .OrderBy(i => i.CreatedAt)
                .ToListAsync(cancel);
            if (invites.Count > 0)
                await WriteJsonAsync(zip, $"collections/{collectionId}/invites.json", invites.Select(i => new
                {
                    i.Id,
                    Role = i.Role.ToString(),
                    i.ManagesPeople,
                    i.ForName,
                    i.CreatedAt,
                    i.ExpiresAt,
                    i.UsedAt,
                    i.RevokedAt,
                }), cancel);

            // The public page of the whole collection, with its settings. What it says is built from the records above.
            // As for links, the page that is on and the ones this person turned on, so an old contact address
            // someone else gave up doesn't reach a person who joined after
            var pages = await db.PublicPages.AsNoTracking()
                .Where(p => p.CollectionId == collectionId && (p.TurnedOffAt == null || p.CreatedBy == person.Id))
                .OrderBy(p => p.CreatedAt)
                .ToListAsync(cancel);
            if (pages.Count > 0)
                await WriteJsonAsync(zip, $"collections/{collectionId}/publicPages.json", pages.Select(p => new
                {
                    p.Id,
                    p.Token,
                    p.CreatedAt,
                    p.UpdatedAt,
                    p.TurnedOffAt,
                    p.Name,
                    p.Title,
                    p.Line,
                    Layout = p.Layout.ToString(),
                    Order = p.Order.ToString(),
                    p.ShowPropagations,
                    p.ShowSwap,
                    p.ShowWishlist,
                    p.ShowStories,
                    p.Searchable,
                    p.Language,
                    p.SwapRequests,
                    p.SwapContact,
                    p.TimeZone,
                }), cancel);

            // The pages for part of the collection that are on now, and the ones this person turned on before.
            var filteredPages = await db.FilteredPublicPages.AsNoTracking()
                .Where(p => p.CollectionId == collectionId && (p.TurnedOffAt == null || p.CreatedBy == person.Id))
                .OrderBy(p => p.CreatedAt)
                .ToListAsync(cancel);
            if (filteredPages.Count > 0)
                await WriteJsonAsync(zip, $"collections/{collectionId}/filteredPublicPages.json", filteredPages.Select(p => new
                {
                    p.Id,
                    p.Token,
                    p.CreatedAt,
                    p.UpdatedAt,
                    p.TurnedOffAt,
                    FilterKind = p.FilterKind.ToString(),
                    p.FilterValue,
                    p.Title,
                    p.Line,
                    Layout = p.Layout.ToString(),
                    Order = p.Order.ToString(),
                    p.ShowPropagations,
                    p.ShowStories,
                    p.Searchable,
                    p.Language,
                    p.TimeZone,
                }), cancel);
        }
    }

    private static async Task WriteRecordsAsync(ZipArchive zip, StiklingDbContext db, Guid collectionId, string kind, CancellationToken cancel)
    {
        var entry = zip.CreateEntry($"collections/{collectionId}/{kind}.json");
        await using var stream = await entry.OpenAsync(cancel);
        await using var writer = new Utf8JsonWriter(stream, new JsonWriterOptions { Indented = true });

        writer.WriteStartArray();
        // In the order of the table's key, so SQL Server reads only this kind's rows and sorts nothing.
        // One kind at a time, since EF Core holds a whole result in memory when it may have to try again
        var records = db.Records.AsNoTracking()
            .Where(r => r.CollectionId == collectionId && r.Kind == kind)
            .OrderBy(r => r.Id)
            .Select(r => r.Data)
            .AsAsyncEnumerable();
        await foreach (var data in records.WithCancellation(cancel))
            writer.WriteRawValue(data, skipInputValidation: true);
        writer.WriteEndArray();
        await writer.FlushAsync(cancel);
    }

    private static string ImageName(PhotoImage image, ReadOnlySpan<byte> head) =>
        $"collections/{image.CollectionId}/photos/{image.PhotoId}{(image.Size == PhotoSize.Full ? "" : "-small")}.{PhotoRules.FormatOf(head)?.Extension ?? "bin"}";

    private static string FileName(StoredFile file, ReadOnlySpan<byte> head) =>
        $"collections/{file.CollectionId}/files/{file.FileId}.{FileRules.FormatOf(head)?.Extension ?? "bin"}";

    private delegate string EntryName<T>(T row, ReadOnlySpan<byte> head);

    /// <summary>
    /// Writes the blobs of these rows into the ZIP in order, leaving out any that aren't in storage. The next
    /// <see cref="OpenAhead"/> are opened while one is written, so the wait for storage to answer isn't added
    /// up over thousands of small images. They are only opened, and their bytes stay on the connection until
    /// their turn, so the memory this takes doesn't grow with the size of the images.
    /// </summary>
    private static async Task WriteBlobsAsync<T>(
        ZipArchive zip, List<T> rows, Func<T, CancellationToken, Task<Stream?>> open, EntryName<T> nameOf, CancellationToken cancel)
    {
        using var stop = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        var opened = new Queue<Task<Stream?>>();
        var next = 0;
        try
        {
            foreach (var row in rows)
            {
                // The one written now, and the ones after it
                while (opened.Count <= OpenAhead && next < rows.Count)
                    opened.Enqueue(open(rows[next++], stop.Token));

                await using var blob = await opened.Dequeue();
                if (blob is not null)
                    await WriteBlobAsync(zip, blob, head => nameOf(row, head), cancel);
            }
        }
        finally
        {
            // Only when the export stopped halfway. What was opened ahead is closed, and how it ended no longer matters
            if (opened.Count > 0)
                await stop.CancelAsync();
            foreach (var left in opened)
            {
                try
                {
                    if (await left is { } unread)
                        await unread.DisposeAsync();
                }
                catch (Exception)
                {
                    // The export has failed already, and that error is the one to pass on
                }
            }
        }
    }

    /// <summary>
    /// Copies a blob into the ZIP as it arrives. Only its first bytes are read ahead, to tell what kind it
    /// is and so which extension it gets. Images and PDFs are compressed already, so they are stored as they are.
    /// </summary>
    private static async Task WriteBlobAsync(ZipArchive zip, Stream blob, Func<ReadOnlySpan<byte>, string> nameOf, CancellationToken cancel)
    {
        var head = new byte[16];
        var read = await blob.ReadAtLeastAsync(head, head.Length, throwOnEndOfStream: false, cancel);

        var entry = zip.CreateEntry(nameOf(head.AsSpan(0, read)), CompressionLevel.NoCompression);
        await using var stream = await entry.OpenAsync(cancel);
        await stream.WriteAsync(head.AsMemory(0, read), cancel);
        await blob.CopyToAsync(stream, cancel);
    }

    private static async Task WriteJsonAsync<T>(ZipArchive zip, string name, T value, CancellationToken cancel)
    {
        var entry = zip.CreateEntry(name);
        await using var stream = await entry.OpenAsync(cancel);
        await JsonSerializer.SerializeAsync(stream, value, Json, cancel);
    }

    private static async Task WriteRawAsync(ZipArchive zip, string name, string json, CancellationToken cancel)
    {
        var entry = zip.CreateEntry(name);
        await using var stream = await entry.OpenAsync(cancel);
        await using var writer = new Utf8JsonWriter(stream, new JsonWriterOptions { Indented = true });
        writer.WriteRawValue(json, skipInputValidation: true);
    }

    private static async Task WriteTextAsync(ZipArchive zip, string name, string text, CancellationToken cancel)
    {
        var entry = zip.CreateEntry(name);
        await using var stream = await entry.OpenAsync(cancel);
        await stream.WriteAsync(Encoding.UTF8.GetBytes(text), cancel);
    }

    private static string Readme(DateTimeOffset now) => $"""
        Your data from Stikling

        This was made on {now:yyyy-MM-dd HH:mm} UTC. It is everything the Stikling server holds
        about you. Data that only lives on your devices and was never synced is not in it.

        account.json      What the sign-in service has about you, such as your name and email
                          address. The app fetched it when you asked for this download, and the
                          Stikling server doesn't keep it. Left out if it wasn't sent.
        person.json       Your account on the Stikling server, with the name other people see.
        settings.json     Your settings, such as the theme. Left out if you have none.
        collections.json  The collections you are in, when you joined, your role in each, whether
                          you manage people there and whether you own it.
        collections/      One folder for each collection, named by its id.
          <kind>.json     The records of one kind, such as plants or timeline, as the app stores
                          them. Something you deleted is in there as only its id and dates, since
                          the rest is removed from the server when it's deleted. A kind of care
                          or measurement you added yourself also keeps its name, and a room, spot
                          or seller you merged into another is kept as it was.
          shareLinks.json The pages shared with a link that are on now, and the ones you turned
                          on, with their settings. Left out if there are none.
          invites.json    The invites you made to the collection, and when they run out or were
                          used or withdrawn. Left out if you made none.
          publicPages.json The public page of the whole collection while it is on, and the ones
                          you turned on before, with their settings. Left out if there are none.
          filteredPublicPages.json The public pages for part of the collection that are on now,
                          and the ones you turned on before, with their settings. Left out if
                          there are none.
          photos/         Your photos. The file name is the photo's id. A file ending in -small
                          is the thumbnail.
          files/          The receipts, plant tags and other files you attached. The file name is
                          the id of the record in files.json, which has the name you gave it.

        The .json files are plain text and open in any text editor.
        """;
}
