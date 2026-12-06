using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;
using Stikling.Api.Auth;
using Stikling.Api.Collections;
using Stikling.Api.Data;
using Stikling.Core.Sync;

namespace Stikling.Api.Photos;

/// <summary>
/// The images of a collection's photos, and how much space they and the attached files use. A photo's record syncs through the records endpoints
/// first, and its images can only be sent once the server has it.
/// </summary>
public static class PhotoEndpoints
{
    public static IEndpointRouteBuilder MapPhotos(this IEndpointRouteBuilder app)
    {
        var photos = app.MapGroup("/collections/{collectionId:guid}/photos");

        // POST: which of these photos have images here. A POST, since a list of ids is too long for an address
        photos.MapPost("/stored", async (Guid collectionId, StoredPhotosRequest request, StiklingDbContext db, CancellationToken cancellation) =>
        {
            var ids = request.Ids ?? [];
            if (ids.Count > PhotoRules.BatchSize)
            {
                return Results.ValidationProblem(new Dictionary<string, string[]>
                {
                    ["ids"] = [$"Ask about at most {PhotoRules.BatchSize} photos at a time."],
                });
            }

            var images = await db.PhotoImages
                .Where(i => i.CollectionId == collectionId && ids.Contains(i.PhotoId))
                .Select(i => new { i.PhotoId, i.Size })
                .ToListAsync(cancellation);

            return Results.Ok(new StoredPhotosResponse(images
                .GroupBy(i => i.PhotoId)
                .Select(g => new StoredPhoto(g.Key, g.Any(i => i.Size == PhotoSize.Full), g.Any(i => i.Size == PhotoSize.Thumbnail)))
                .ToList()));
        })
        .RequireAuthorization(CollectionPolicies.View)
        .WithJsonBodyLimit(JsonBodyLimits.Small);

        photos.MapGet("/usage", async (Guid collectionId, StiklingDbContext db, IOptions<PhotoOptions> options) =>
            new PhotoUsage(await UsedAsync(db, collectionId), options.Value.MaxBytesPerCollection))
        .RequireAuthorization(CollectionPolicies.View);

        photos.MapGet("/{photoId:guid}/{size}", async (Guid collectionId, Guid photoId, string size, HttpContext http, StiklingDbContext db, PhotoStorage storage) =>
        {
            if (ParseSize(size) is not { } which)
                return Results.NotFound();

            // Only the app reads these, with a token. The share and public pages serve theirs inline, to be opened in a tab.
            http.Response.Headers.ContentDisposition = "attachment";

            return await ImageAsync(db, storage, collectionId, photoId, which, http.RequestAborted);
        })
        .RequireAuthorization(CollectionPolicies.View);

        // PUT: the image as it is stored on the device, a WebP or a JPEG, as the body
        photos.MapPut("/{photoId:guid}/{size}", async (
            Guid collectionId, Guid photoId, string size, HttpRequest request, HttpContext http,
            StiklingDbContext db, PhotoStorage storage, IOptions<PhotoOptions> options, TimeProvider clock) =>
        {
            if (ParseSize(size) is not { } which)
                return Results.NotFound();

            // A helper may only send images for a photo they added themselves. Checked here so an image
            // that would be refused isn't read or stored, and again below with the collection locked
            var caller = http.Rights();
            if (await HelperProblemAsync(db, collectionId, photoId, caller) is { } refused)
                return refused;

            // The record says whether the photo is still wanted
            if (await PhotoProblemAsync(db, collectionId, photoId) is { } problem)
                return problem;

            if (await ReadImageAsync(request, http.RequestAborted) is not { } image)
                return Results.Problem($"An image can be at most {PhotoRules.MaxImageBytes} bytes.", statusCode: StatusCodes.Status413PayloadTooLarge);
            if (PhotoRules.FormatOf(image) is null)
                return Results.Problem("The image needs to be a WebP or a JPEG.", statusCode: StatusCodes.Status415UnsupportedMediaType);

            var limit = options.Value.MaxBytesPerCollection;
            if (await UsedAfterAsync(db, collectionId, photoId, which, image.Length) > limit)
                return Full(limit);

            // A blob of its own, so an image that is refused below never overwrites the one already kept
            var blobName = PhotoStorage.NewBlobName(collectionId, photoId, which);
            await storage.SaveAsync(blobName, BinaryData.FromBytes(image), http.RequestAborted);

            (IResult Result, string? Unused) outcome;
            try
            {
                outcome = await db.RetryingAsync(async () =>
                {
                    // Checked again while no other change to the collection can happen, since two devices can
                    // send images at once, the photo may have been deleted, and the caller may have been
                    // removed or made a viewer since the request came in
                    await using var transaction = await db.Database.BeginTransactionAsync();
                    await db.LockCollectionAsync(collectionId);

                    var existing = await db.PhotoImages.FindAsync(collectionId, photoId, which);
                    // A retry after a dropped commit reply sees the row already pointing at this upload
                    if (existing?.BlobName == blobName)
                        return (Results.NoContent(), (string?)null);

                    if (await db.RightsNowAsync(collectionId, caller.PersonId) is not { } rights || !rights.Allows(CollectionRight.Help))
                        return (CollectionPolicies.NoLongerAllowed(), (string?)blobName);
                    if (await HelperProblemAsync(db, collectionId, photoId, rights) is { } nowRefused)
                        return (nowRefused, blobName);
                    if (await PhotoProblemAsync(db, collectionId, photoId) is { } nowProblem)
                        return (nowProblem, blobName);
                    if (await UsedAfterAsync(db, collectionId, photoId, which, image.Length) > limit)
                        return (Full(limit), blobName);

                    string? replaced = null;
                    if (existing is null)
                    {
                        db.PhotoImages.Add(new PhotoImage
                        {
                            CollectionId = collectionId,
                            PhotoId = photoId,
                            Size = which,
                            Bytes = image.Length,
                            UploadedAt = clock.GetUtcNow(),
                            BlobName = blobName,
                        });
                    }
                    else
                    {
                        replaced = PhotoStorage.BlobNameOf(existing);
                        existing.Bytes = image.Length;
                        existing.UploadedAt = clock.GetUtcNow();
                        existing.BlobName = blobName;
                    }

                    await db.SaveChangesAsync();
                    await transaction.CommitAsync();
                    return (Results.NoContent(), replaced);
                });
            }
            catch
            {
                try
                {
                    var kept = await db.PhotoImages.AsNoTracking()
                        .AnyAsync(i => i.CollectionId == collectionId && i.PhotoId == photoId && i.Size == which && i.BlobName == blobName);
                    if (!kept)
                        await storage.DeleteAsync([blobName]);
                }
                catch
                {
                    // If the database cannot confirm whether the commit landed, leave the blob rather than risking a dangling row
                }
                throw;
            }

            // The blob nothing points at now: the one just sent when it was refused, or the image it
            // replaced. Deleted after the transaction, so the collection isn't locked while storage answers
            if (outcome.Unused is { } unused)
                await storage.DeleteAsync([unused]);
            return outcome.Result;
        })
        .RequireAuthorization(CollectionPolicies.Help);

        return app;
    }

    internal static PhotoSize? ParseSize(string size) => size switch
    {
        "full" => PhotoSize.Full,
        "thumb" => PhotoSize.Thumbnail,
        _ => null,
    };

    /// <summary>
    /// The image with the content type it was saved as, or 404 when it isn't there. The share page
    /// serves its images through this too, after it has decided the photo may be seen. Only the first
    /// bytes are read to tell what kind it is, and the rest goes straight from storage to the response.
    /// </summary>
    internal static async Task<IResult> ImageAsync(
        StiklingDbContext db, PhotoStorage storage, Guid collectionId, Guid photoId, PhotoSize which, CancellationToken cancellationToken = default)
    {
        var row = await db.PhotoImages.AsNoTracking()
            .Where(i => i.CollectionId == collectionId && i.PhotoId == photoId && i.Size == which)
            .Select(i => new { i.BlobName })
            .SingleOrDefaultAsync(cancellationToken);
        if (row is null)
            return Results.NotFound();

        var blobName = row.BlobName ?? PhotoStorage.LegacyBlobName(collectionId, photoId, which);
        if (await storage.OpenAsync(blobName, cancellationToken) is not { } stream)
            return Results.NotFound();

        return await StreamedAsync(stream, head => (PhotoRules.FormatOf(head) ?? ImageFormat.Jpeg).ContentType, cancellationToken);
    }

    /// <summary>
    /// Sends a stream from storage on to the response, with a content type told from its first bytes.
    /// Nothing but those bytes is held in memory.
    /// </summary>
    internal static async Task<IResult> StreamedAsync(Stream stream, Func<ReadOnlySpan<byte>, string> contentTypeOf, CancellationToken cancellationToken)
    {
        var head = new byte[16];
        int read;
        try
        {
            read = await stream.ReadAtLeastAsync(head, head.Length, throwOnEndOfStream: false, cancellationToken);
        }
        catch
        {
            await stream.DisposeAsync();
            throw;
        }

        return Results.Stream(async body =>
        {
            await using (stream)
            {
                await body.WriteAsync(head.AsMemory(0, read));
                await stream.CopyToAsync(body);
            }
        }, contentTypeOf(head.AsSpan(0, read)));
    }

    /// <summary>The space the collection's photo images and attached files take together. They share one limit.</summary>
    internal static async Task<long> UsedAsync(StiklingDbContext db, Guid collectionId) =>
        await db.PhotoImages.Where(i => i.CollectionId == collectionId).SumAsync(i => i.Bytes)
        + await db.StoredFiles.Where(f => f.CollectionId == collectionId).SumAsync(f => f.Bytes);

    /// <summary>What the collection would use with this image, counting a replaced one only once.</summary>
    private static async Task<long> UsedAfterAsync(StiklingDbContext db, Guid collectionId, Guid photoId, PhotoSize size, long bytes)
    {
        var replaced = await db.PhotoImages
            .Where(i => i.CollectionId == collectionId && i.PhotoId == photoId && i.Size == size)
            .SumAsync(i => i.Bytes);
        return await UsedAsync(db, collectionId) - replaced + bytes;
    }

    /// <summary>Why someone who isn't an editor can't send images for this photo, or null when they can: only for a photo they added themselves.</summary>
    private static async Task<IResult?> HelperProblemAsync(StiklingDbContext db, Guid collectionId, Guid photoId, MemberRights rights)
    {
        if (rights.Allows(CollectionRight.Edit))
            return null;

        var owner = await db.Records
            .Where(r => r.CollectionId == collectionId && r.Kind == SyncKinds.Photos && r.Id == photoId)
            .Select(r => new { r.CreatedBy })
            .SingleOrDefaultAsync();
        return owner is not null && owner.CreatedBy != rights.PersonId
            ? Results.Problem(PeopleRules.HelperOwnershipProblem, statusCode: StatusCodes.Status403Forbidden)
            : null;
    }

    /// <summary>Why the photo can't have images, or null when it can.</summary>
    private static async Task<IResult?> PhotoProblemAsync(StiklingDbContext db, Guid collectionId, Guid photoId)
    {
        var record = await db.Records
            .Where(r => r.CollectionId == collectionId && r.Kind == SyncKinds.Photos && r.Id == photoId)
            .Select(r => new { r.DeletedAt })
            .SingleOrDefaultAsync();

        if (record is null)
            return Results.Problem("Send the photo's record before its images.", statusCode: StatusCodes.Status404NotFound);
        if (record.DeletedAt is not null)
            return Results.Problem("The photo was deleted.", statusCode: StatusCodes.Status410Gone);
        return null;
    }

    private static IResult Full(long limit) =>
        Results.Problem(
            $"The collection's photos have used all of their {limit / (1024 * 1024)} MB.",
            statusCode: StatusCodes.Status507InsufficientStorage);

    /// <summary>The body, or null when it's larger than an image may be.</summary>
    private static async Task<byte[]?> ReadImageAsync(HttpRequest request, CancellationToken cancellationToken)
    {
        if (request.ContentLength > PhotoRules.MaxImageBytes)
            return null;

        using var image = new MemoryStream();
        var chunk = new byte[81920];
        int read;
        while ((read = await request.Body.ReadAsync(chunk, cancellationToken)) > 0)
        {
            image.Write(chunk, 0, read);
            if (image.Length > PhotoRules.MaxImageBytes)
                return null;
        }

        return image.ToArray();
    }
}
