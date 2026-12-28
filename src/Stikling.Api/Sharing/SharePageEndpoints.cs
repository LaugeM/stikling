using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Http.HttpResults;
using Microsoft.AspNetCore.Http.Metadata;
using Microsoft.AspNetCore.Components.Endpoints;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Caching.Memory;
using Microsoft.Extensions.Options;
using Stikling.Api.Data;
using Stikling.Api.Photos;
using Stikling.Api.Sync;
using Stikling.Core.Models;
using Stikling.Core.Sharing;
using Stikling.Core.Sync;

namespace Stikling.Api.Sharing;

/// <summary>
/// The public pages of share links, the only part of the API anyone can reach without signing in.
/// What a page shows is decided in Core's <see cref="SharePage"/>. This file finds the records,
/// checks the link, and hands the result to a component that writes the HTML.
/// </summary>
public static class SharePageEndpoints
{
    /// <summary>Where the public pages are, before the share host's addresses are rewritten to it.</summary>
    public const string Prefix = "/s";

    /// <summary>No scripts, no frames, nothing from elsewhere but the app's font.</summary>
    public const string ContentSecurityPolicy =
        "default-src 'none'; img-src 'self'; style-src 'unsafe-inline'; font-src https://stikling.app; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

    public static IEndpointRouteBuilder MapSharePages(this IEndpointRouteBuilder app)
    {
        var pages = app.MapGroup(Prefix).AddEndpointFilter(async (context, next) =>
        {
            var headers = context.HttpContext.Response.Headers;
            headers["X-Robots-Tag"] = "noindex, nofollow";
            headers["Content-Security-Policy"] = ContentSecurityPolicy;
            headers["Referrer-Policy"] = "no-referrer";
            return await next(context);
        });

        pages.MapGet("/{token}", async (string token, HttpContext http, StiklingDbContext db, IOptions<ShareOptions> options, IMemoryCache cache, TimeProvider clock) =>
        {
            http.Response.Headers.CacheControl = "no-cache";

            if (token.StartsWith('@'))
                return await PublicPagePages.FrontAsync(http, db, options.Value, token, clock);

            var looked = await LookUpAsync(db, cache, token, clock, http.RequestAborted);
            // Not the token of a share link: it may be the address of a collection's public page
            if (looked.Status == StatusCodes.Status404NotFound && !looked.IsLink && token.Length <= MaxTokenLength)
                return await PublicPagePages.FrontAsync(http, db, options.Value, token, clock);
            if (looked.Status is { } status)
                return Gone(status);
            var (link, zone, _, model, thumbnails, content) = looked.Page!;

            // The token as it is stored, never as it was typed, since SQL Server matches it with trailing spaces
            token = link.Token;
            var url = options.Value.UrlOf(token);
            var prefix = options.Value.IsShareHost(http.Request.Host.Host) ? $"/{token}" : $"{Prefix}/{token}";
            var keepUrl = $"{options.Value.AppUrl.TrimEnd('/')}/received/{token}";

            // The link was looked up above, so one that was turned off is 410 whatever the caller holds
            if (AnswerTag.IsHeldBy(http, AnswerTag.Of(content, prefix, url, options.Value.AppUrl)))
                return Results.StatusCode(StatusCodes.Status304NotModified);

            return new RazorComponentResult<SharePageView>(new
            {
                Page = model,
                PageUrl = url,
                ImagePrefix = prefix,
                AbsoluteImagePrefix = url,
                Thumbnails = thumbnails,
                UpdatedDay = DayIn(model.Updated, zone),
                KeepUrl = keepUrl,
            });
        });

        // A frozen copy of the page for someone who was given the plant, which they keep in their own app
        pages.MapGet("/{token}/copy", async (string token, HttpContext http, StiklingDbContext db, IMemoryCache cache, TimeProvider clock) =>
        {
            http.Response.Headers.CacheControl = "no-cache";

            var looked = await LookUpAsync(db, cache, token, clock, http.RequestAborted);
            if (looked.Status is { } status)
                return Results.StatusCode(status);
            var (_, zone, subject, model, _, _) = looked.Page!;
            if (!model.CanKeep)
                return Results.NotFound();

            return Results.Ok(subject switch
            {
                Plant plant => ShareCopy.ForPlant(model, plant, zone),
                Propagation propagation => ShareCopy.ForPropagation(model, propagation, zone),
                _ => throw new InvalidOperationException("A link is to a plant or a propagation."),
            });
        });

        pages.MapGet("/{token}/photos/{photoId:guid}/{size}", async (
            string token, Guid photoId, string size, HttpContext http, StiklingDbContext db, PhotoStorage storage) =>
        {
            // An address starting with @ is a page's name. Otherwise it is a share link's token if there is one, or else a page's token
            var link = token.StartsWith('@') ? null : await FindAsync(db, token, http.RequestAborted);
            if (link is null)
            {
                return token.StartsWith('@') || token.Length <= MaxTokenLength
                    ? await PublicPagePages.PhotoAsync(http, db, storage, token, photoId, size)
                    : Results.NotFound();
            }
            if (link.TurnedOffAt is not null)
                return Results.StatusCode(StatusCodes.Status410Gone);
            if (PhotoEndpoints.ParseSize(size) is not { } which)
                return Results.NotFound();

            // Read on every request and never kept, so a photo that is left out or deleted is gone at once
            var subjectKind = ShareLinkEndpoints.KindOf(link.SubjectType);
            var row = await db.Records.AsNoTracking()
                .Where(r => r.CollectionId == link.CollectionId && r.Kind == SyncKinds.Photos && r.Id == photoId && r.DeletedAt == null)
                .Select(r => new
                {
                    r.Data,
                    HasSubject = db.Records.Any(s => s.CollectionId == link.CollectionId && s.Kind == subjectKind && s.Id == link.SubjectId && s.DeletedAt == null),
                    Image = db.PhotoImages
                        .Where(i => i.CollectionId == link.CollectionId && i.PhotoId == photoId && i.Size == which)
                        .Select(i => new { i.BlobName })
                        .FirstOrDefault(),
                })
                .SingleOrDefaultAsync(http.RequestAborted);

            // The same rules the page follows: the subject's own photos, not a reference photo, and not one that is left out
            if (row is not { HasSubject: true, Image: not null } || SentRecord.Read<Photo>(row.Data) is not { } photo || photo.IsDeleted || photo.IsReference || link.LeftOutPhotoIds.Contains(photoId))
                return Results.NotFound();
            var own = photo.SubjectType == link.SubjectType && photo.SubjectId == link.SubjectId;
            if (!own && !(link.SubjectType == SubjectType.Plant && await IsRootingPhotoAsync(db, link, photo, http.RequestAborted)))
                return Results.NotFound();

            var image = await PhotoEndpoints.ImageInAsync(storage, row.Image.BlobName ?? PhotoStorage.LegacyBlobName(link.CollectionId, photoId, which), http.RequestAborted);
            if (image is not IStatusCodeHttpResult { StatusCode: StatusCodes.Status404NotFound })
            {
                http.Response.Headers.CacheControl = "public, max-age=300";
                // The app fetches these with CORS when someone keeps a copy, so a copy cached from the page itself mustn't be reused for it
                http.Response.Headers.Append("Vary", "Origin");
            }
            return image;
        });

        PublicPagePages.Map(pages);

        return app;
    }

    /// <summary>A token is 22 characters, so anything much longer is somebody trying things.</summary>
    private const int MaxTokenLength = 40;

    // A plant's page also shows the rooting it came from, so those photos of the propagation are served too
    private static async Task<bool> IsRootingPhotoAsync(StiklingDbContext db, ShareLink link, Photo photo, CancellationToken cancellationToken)
    {
        if (photo.SubjectType != SubjectType.Propagation)
            return false;
        var plant = await OneAsync<Plant>(db, link.CollectionId, "plants", link.SubjectId, cancellationToken);
        if (plant?.FromPropagationId != photo.SubjectId)
            return false;
        var from = await OneAsync<Propagation>(db, link.CollectionId, "propagations", photo.SubjectId, cancellationToken);
        var zone = link.TimeZone is not null && TimeZoneInfo.TryFindSystemTimeZoneById(link.TimeZone, out var found) ? found : TimeZoneInfo.Utc;
        return SharePage.RootingPhotos(plant, from, [photo], zone).Count > 0;
    }

    /// <param name="Thumbnails">The photos on the page that have a small image.</param>
    /// <param name="Content">A hash of all the page says, for its ETag.</param>
    private sealed record Found(ShareLink Link, TimeZoneInfo Zone, Entity Subject, SharePageModel Model, HashSet<Guid> Thumbnails, string Content);

    // The link and what its page shows, or the status to answer with: 404 for an unknown token or a subject that is gone, 410 for a link turned off
    private sealed record Lookup(int? Status, Found? Page, bool IsLink = true);

    /// <summary>
    /// Everything a page can change with: the link's settings, the collection's last change number, the images
    /// that have arrived and the day. Two that are equal give the same page.
    /// </summary>
    private sealed record PageState(
        Guid LinkId, bool ShowNotes, string? Name, string? Line, string LeftOut, string? TimeZone, long Version, int Images, DateTimeOffset? LastImage, DateOnly Today);

    private sealed record KeptPage(PageState State, Found Page);

    /// <summary>
    /// The link is read on every request, together with the state of its collection, in one query. The page made
    /// from it is kept in memory, and only used again when that state is exactly what it was made from. So a link
    /// that is turned off, or a note or photo that is hidden, is gone on the next request. How long a page is
    /// kept only decides how long it takes up memory.
    /// </summary>
    private static async Task<Lookup> LookUpAsync(StiklingDbContext db, IMemoryCache cache, string token, TimeProvider clock, CancellationToken cancellationToken)
    {
        var now = token.Length > MaxTokenLength
            ? null
            : await db.ShareLinks.AsNoTracking()
                .Where(l => l.Token == token)
                .Select(l => new
                {
                    Link = l,
                    Version = db.Collections.Where(c => c.Id == l.CollectionId).Select(c => c.LastVersion).FirstOrDefault(),
                    Images = db.PhotoImages.Count(i => i.CollectionId == l.CollectionId),
                    LastImage = db.PhotoImages.Where(i => i.CollectionId == l.CollectionId).Max(i => (DateTimeOffset?)i.UploadedAt),
                })
                .SingleOrDefaultAsync(cancellationToken);
        if (now is null)
            return new Lookup(StatusCodes.Status404NotFound, null, IsLink: false);
        var link = now.Link;
        var key = (typeof(KeptPage), link.Id);
        if (link.TurnedOffAt is not null)
        {
            cache.Remove(key);
            return new Lookup(StatusCodes.Status410Gone, null);
        }

        var zone = link.TimeZone is not null && TimeZoneInfo.TryFindSystemTimeZoneById(link.TimeZone, out var found) ? found : TimeZoneInfo.Utc;
        var today = DayIn(clock.GetUtcNow(), zone);

        // Read before the records, so a change that arrives in between makes the next request read them again
        var state = new PageState(
            link.Id, link.ShowNotes, link.Name, link.Line, string.Join(',', link.LeftOutPhotoIds), link.TimeZone, now.Version, now.Images, now.LastImage, today);
        if (cache.TryGetValue(key, out KeptPage? kept) && kept!.State == state)
            return new Lookup(null, kept.Page);

        var settings = new ShareLinkSettings(link.ShowNotes, link.Name, link.Line, link.LeftOutPhotoIds);
        var page = link.SubjectType switch
        {
            SubjectType.Plant => await PlantPageAsync(db, link, settings, zone, today, cancellationToken),
            SubjectType.Propagation => await PropagationPageAsync(db, link, settings, zone, today, cancellationToken),
            _ => null,
        };
        if (page is not var (subject, subjectJson, model, small))
        {
            cache.Remove(key);
            return new Lookup(StatusCodes.Status404NotFound, null);
        }

        var thumbnails = model.Items.SelectMany(i => i.Photos).Select(p => p.Id).Where(small.Contains).ToHashSet();
        var content = JsonSerializer.SerializeToUtf8Bytes(new { model, thumbnails = thumbnails.Order(), updated = DayIn(model.Updated, zone) });
        var made = new Found(link, zone, subject, model, thumbnails, Convert.ToHexStringLower(SHA256.HashData(content)));
        cache.Set(key, new KeptPage(state, made), new MemoryCacheEntryOptions
        {
            // The cache holds 10,000 of these in all, so counted in kilobytes the pages can't fill the server's memory.
            // The plant or propagation is kept too, and can hold much more than its page says
            Size = CacheSize(content.Length, subjectJson, state.LeftOut, link.LeftOutPhotoIds.Count, thumbnails.Count),
            SlidingExpiration = TimeSpan.FromMinutes(5),
            AbsoluteExpirationRelativeToNow = TimeSpan.FromMinutes(30),
        });
        return new Lookup(null, made);
    }

    // The state keeps the joined ids as well as the link and thumbnail collections.
    internal static long CacheSize(int contentBytes, string subjectJson, string leftOut, int omitted, int thumbnails)
    {
        long bytes = (long)contentBytes + Encoding.UTF8.GetByteCount(subjectJson) + Encoding.UTF8.GetByteCount(leftOut) + 16L * (omitted + thumbnails);
        return Math.Max(1, (bytes + 1023) / 1024);
    }

    /// <summary>The small page for a link that isn't there (404) or was turned off (410).</summary>
    internal static IResult Gone(int status) => new RazorComponentResult<ShareGone> { StatusCode = status };

    private static Task<ShareLink?> FindAsync(StiklingDbContext db, string token, CancellationToken cancellationToken) =>
        token.Length > MaxTokenLength
            ? Task.FromResult<ShareLink?>(null)
            : db.ShareLinks.AsNoTracking().SingleOrDefaultAsync(l => l.Token == token, cancellationToken);

    internal static DateOnly DayIn(DateTimeOffset moment, TimeZoneInfo zone) =>
        DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(moment, zone).DateTime);

    private static async Task<(Entity Subject, string SubjectJson, SharePageModel Model, HashSet<Guid> Thumbnails)?> PlantPageAsync(
        StiklingDbContext db, ShareLink link, ShareLinkSettings settings, TimeZoneInfo zone, DateOnly today, CancellationToken cancellationToken)
    {
        var (plant, json) = await StoredAsync<Plant>(db, link.CollectionId, "plants", link.SubjectId, cancellationToken);
        if (plant is null)
            return null;

        var parent = plant.ParentPlantId is { } parentId ? await OneAsync<Plant>(db, link.CollectionId, "plants", parentId, cancellationToken) : null;
        var from = plant.FromPropagationId is { } fromId ? await OneAsync<Propagation>(db, link.CollectionId, "propagations", fromId, cancellationToken) : null;
        var taken = await ByPropertyAsync<Propagation>(db, link.CollectionId, "propagations", "parentPlantId", plant.Id, cancellationToken);

        // With the rooting it came from: the propagation's photos and entries, which ForPlant cuts off at the day it was potted up
        var (photos, entries, received) = await AboutAsync(db, link.CollectionId, plant.Id, from?.Id, cancellationToken);

        var propagations = taken.ToDictionary(p => p.Id);
        if (from is not null)
            propagations[from.Id] = from;

        var (shown, small) = await ImagesAsync(db, link.CollectionId, photos, cancellationToken);
        return (plant, json, SharePage.ForPlant(plant, parent, from, taken, shown, entries, received, propagations, settings, zone, today), small);
    }

    private static async Task<(Entity Subject, string SubjectJson, SharePageModel Model, HashSet<Guid> Thumbnails)?> PropagationPageAsync(
        StiklingDbContext db, ShareLink link, ShareLinkSettings settings, TimeZoneInfo zone, DateOnly today, CancellationToken cancellationToken)
    {
        var (propagation, json) = await StoredAsync<Propagation>(db, link.CollectionId, "propagations", link.SubjectId, cancellationToken);
        if (propagation is null)
            return null;

        var parent = propagation.ParentPlantId is { } parentId ? await OneAsync<Plant>(db, link.CollectionId, "plants", parentId, cancellationToken) : null;
        var (photos, entries, received) = await AboutAsync(db, link.CollectionId, propagation.Id, null, cancellationToken);
        var (shown, small) = await ImagesAsync(db, link.CollectionId, photos, cancellationToken);
        return (propagation, json, SharePage.ForPropagation(propagation, parent, shown, entries, received, settings, zone, today), small);
    }

    /// <summary>The photos, timeline entries and received histories of a subject, and of the propagation it came from, in one query.</summary>
    private static async Task<(List<Photo> Photos, List<TimelineEntry> Entries, List<ReceivedHistory> Received)> AboutAsync(
        StiklingDbContext db, Guid collectionId, Guid subjectId, Guid? fromId, CancellationToken cancellationToken)
    {
        var second = fromId ?? subjectId;
        var rows = await db.Records.AsNoTracking()
            .Where(r => r.CollectionId == collectionId && r.DeletedAt == null
                && (r.Kind == SyncKinds.Photos || r.Kind == "timeline" || r.Kind == "receivedHistories")
                && (r.SubjectId == subjectId || r.SubjectId == second))
            .Select(r => new { r.Kind, r.SubjectId, r.Data })
            .ToListAsync(cancellationToken);

        // The subject's own first
        List<T> Of<T>(string kind) where T : Entity =>
            rows.Where(r => r.Kind == kind).OrderBy(r => r.SubjectId == subjectId ? 0 : 1)
                .Select(r => SentRecord.Read<T>(r.Data)).OfType<T>().Where(r => !r.IsDeleted).ToList();
        return (Of<Photo>(SyncKinds.Photos), Of<TimelineEntry>("timeline"), Of<ReceivedHistory>("receivedHistories"));
    }

    // The photos whose image has arrived, and which photos have a small one
    private static async Task<(List<Photo> Shown, HashSet<Guid> Thumbnails)> ImagesAsync(
        StiklingDbContext db, Guid collectionId, List<Photo> photos, CancellationToken cancellationToken)
    {
        var ids = photos.Select(p => p.Id).ToList();
        var images = await db.PhotoImages.AsNoTracking()
            .Where(i => i.CollectionId == collectionId && ids.Contains(i.PhotoId))
            .Select(i => new { i.PhotoId, i.Size })
            .ToListAsync(cancellationToken);
        var full = images.Where(i => i.Size == PhotoSize.Full).Select(i => i.PhotoId).ToHashSet();
        var small = images.Where(i => i.Size == PhotoSize.Thumbnail).Select(i => i.PhotoId).ToHashSet();
        return (photos.Where(p => full.Contains(p.Id)).ToList(), small);
    }

    // A photo's record syncs before its image does, and a page shouldn't show an image that isn't there yet
    internal static async Task<List<Photo>> WithImagesAsync(
        StiklingDbContext db, Guid collectionId, List<Photo> photos, CancellationToken cancellationToken)
    {
        var ids = photos.Select(p => p.Id).ToList();
        var there = await db.PhotoImages.AsNoTracking()
            .Where(i => i.CollectionId == collectionId && i.Size == PhotoSize.Full && ids.Contains(i.PhotoId))
            .Select(i => i.PhotoId)
            .ToListAsync(cancellationToken);
        var set = there.ToHashSet();
        return photos.Where(p => set.Contains(p.Id)).ToList();
    }

    internal static async Task<T?> OneAsync<T>(
        StiklingDbContext db, Guid collectionId, string kind, Guid id, CancellationToken cancellationToken = default) where T : Entity =>
        (await StoredAsync<T>(db, collectionId, kind, id, cancellationToken)).Record;

    // Keep the stored JSON so the cache can count its UTF-8 bytes without serializing the record again.
    private static async Task<(T? Record, string Json)> StoredAsync<T>(
        StiklingDbContext db, Guid collectionId, string kind, Guid id, CancellationToken cancellationToken) where T : Entity
    {
        var data = await db.Records.AsNoTracking()
            .Where(r => r.CollectionId == collectionId && r.Kind == kind && r.Id == id && r.DeletedAt == null)
            .Select(r => r.Data)
            .SingleOrDefaultAsync(cancellationToken);
        return data is null || SentRecord.Read<T>(data) is not { IsDeleted: false } record ? (null, "") : (record, data);
    }

    /// <summary>
    /// The records of one kind whose JSON has this property set to this id, found in SQL so a page
    /// view doesn't read the whole collection. The names are camelCase, as the app stores them.
    /// </summary>
    internal static async Task<List<T>> ByPropertyAsync<T>(
        StiklingDbContext db, Guid collectionId, string kind, string property, Guid value, CancellationToken cancellationToken)
        where T : Entity
    {
        // The one most pages look up has a column of its own with an index, so its JSON isn't read
        if (property == "subjectId")
        {
            var subject = await db.Records.AsNoTracking()
                .Where(r => r.CollectionId == collectionId && r.Kind == kind && r.DeletedAt == null && r.SubjectId == value)
                .Select(r => r.Data)
                .ToListAsync(cancellationToken);
            return subject.Select(SentRecord.Read<T>).OfType<T>().Where(r => !r.IsDeleted).ToList();
        }

        var path = $"$.{property}";
        var wanted = value.ToString();
        var rows = await db.Records
            .FromSql($"SELECT * FROM [Records] WHERE [CollectionId] = {collectionId} AND [Kind] = {kind} AND [DeletedAt] IS NULL AND JSON_VALUE([Data], {path}) = {wanted}")
            .AsNoTracking()
            .Select(r => r.Data)
            .ToListAsync(cancellationToken);
        return rows.Select(SentRecord.Read<T>).OfType<T>().Where(r => !r.IsDeleted).ToList();
    }
}
