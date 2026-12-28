using System.Globalization;
using System.Text;
using System.Xml.Linq;
using Microsoft.AspNetCore.Http.HttpResults;
using Microsoft.AspNetCore.Http.Metadata;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;
using Stikling.Api.Data;
using Stikling.Api.Photos;
using Stikling.Api.Sync;
using Stikling.Core.Compare;
using Stikling.Core.Models;
using Stikling.Core.Sharing;
using Stikling.Core.Sync;

namespace Stikling.Api.Sharing;

/// <summary>What the views of a public page need besides the page itself.</summary>
/// <param name="Language">en or da.</param>
/// <param name="Title">The title of the whole page.</param>
/// <param name="LinkPrefix">The start of the paths on this page, like /s/@fern or /@fern.</param>
/// <param name="PageUrl">The address of the page being drawn, in full.</param>
/// <param name="RootUrl">The address of the page's front, in full.</param>
/// <param name="Canonical">The address search engines should use for this page, when it has a name.</param>
/// <param name="CompareUrl">The app's page that compares this page with your own lists, with the address as it was asked for.</param>
/// <param name="SwapContact">The contact link, only when the page is open to swap requests.</param>
public sealed record PublicPageContext(
    string Language,
    string Title,
    string LinkPrefix,
    string PageUrl,
    string RootUrl,
    string? Canonical,
    bool Searchable,
    DateOnly UpdatedDay,
    PublicPageLayout Layout,
    bool StoriesOn,
    IReadOnlyList<PublicPartLink> Links,
    HashSet<Guid> Thumbnails,
    string CompareUrl = "",
    string? SwapContact = null);

/// <summary>
/// The public pages of whole collections and of parts of them, which anyone can open. What they show is decided in Core's
/// <see cref="PublicCollectionPage"/>. This file finds the page and the records, and hands the result
/// to a component that writes the HTML. They share the address space of <see cref="SharePageEndpoints"/>:
/// the address is a token or a name with a leading @.
/// </summary>
public static class PublicPagePages
{
    /// <summary>Most urls a sitemap can hold.</summary>
    private const int MaxSitemapUrls = 50_000;

    internal static void Map(RouteGroupBuilder pages)
    {
        pages.MapGet("/robots.txt", (HttpContext http, IOptions<ShareOptions> options) =>
        {
            if (string.IsNullOrWhiteSpace(options.Value.BaseUrl))
                return Results.NotFound();
            Asked(http);
            return Results.Text($"User-agent: *\nAllow: /\nSitemap: {options.Value.BaseUrl.TrimEnd('/')}/sitemap.xml\n", "text/plain");
        });

        pages.MapGet("/sitemap.xml", async (HttpContext http, StiklingDbContext db, IOptions<ShareOptions> options, TimeProvider clock) =>
        {
            if (string.IsNullOrWhiteSpace(options.Value.BaseUrl))
                return Results.NotFound();
            Asked(http);

            // Building it reads every listed collection, so it is kept for a while instead of built on every request,
            // and only one request builds it while the others wait for that one
            var keptFor = TimeSpan.FromMinutes(options.Value.SitemapCacheMinutes);
            var kept = sitemap;
            if (kept is null || clock.GetUtcNow() - kept.At >= keptFor)
            {
                await sitemapBuilding.WaitAsync(http.RequestAborted);
                try
                {
                    kept = sitemap;
                    if (kept is null || clock.GetUtcNow() - kept.At >= keptFor)
                        sitemap = kept = new KeptSitemap(await SitemapAsync(db, options.Value, http.RequestAborted), clock.GetUtcNow());
                }
                finally
                {
                    sitemapBuilding.Release();
                }
            }
            return Results.Text(kept.Xml, "application/xml", Encoding.UTF8);
        });

        foreach (var (segment, kind) in new[]
        {
            ("plants", PublicPartKind.Plants), ("cuttings", PublicPartKind.Cuttings),
            ("swap", PublicPartKind.Swap), ("wishlist", PublicPartKind.Wishlist),
        })
        {
            var which = kind;
            pages.MapGet($"/{{address}}/{segment}", (string address, HttpContext http, StiklingDbContext db, IOptions<ShareOptions> options, TimeProvider clock) =>
                PartAsync(http, db, options.Value, address, which, segment, clock));
        }

        // What the page shows, as a list the app can compare with its own. Open to the app's origin like the rest.
        pages.MapGet("/{address}/compare", (string address, HttpContext http, StiklingDbContext db, IOptions<ShareOptions> options) =>
            CompareAsync(http, db, options.Value, address));

        pages.MapGet("/{address}/plants/{id:guid}", (string address, Guid id, HttpContext http, StiklingDbContext db, IOptions<ShareOptions> options, TimeProvider clock) =>
            StoryAsync(http, db, options.Value, address, id, SubjectType.Plant, clock));
        pages.MapGet("/{address}/cuttings/{id:guid}", (string address, Guid id, HttpContext http, StiklingDbContext db, IOptions<ShareOptions> options, TimeProvider clock) =>
            StoryAsync(http, db, options.Value, address, id, SubjectType.Propagation, clock));
    }

    // robots.txt and the sitemap are for the search engines, so the group's noindex doesn't belong on them
    private static void Asked(HttpContext http)
    {
        http.Response.Headers.Remove("X-Robots-Tag");
        http.Response.Headers.CacheControl = "public, max-age=3600";
    }

    // The page an address stands for

    // Either a whole-collection page or a filtered page, normalized to one shape for rendering
    private sealed record ResolvedPage(
        Guid CollectionId,
        string Token,
        string? Name,
        string? Title,
        string? Line,
        PublicPageLayout Layout,
        PublicPageOrder Order,
        bool ShowPropagations,
        bool ShowSwap,
        bool ShowWishlist,
        bool ShowStories,
        bool Searchable,
        string Language,
        bool SwapRequests,
        string? SwapContact,
        string? TimeZone,
        DateTimeOffset CreatedAt,
        DateTimeOffset UpdatedAt,
        PublicPageFilter? Filter)
    {
        public static ResolvedPage From(PublicPage p) => new(
            p.CollectionId, p.Token, p.Name, p.Title, p.Line, p.Layout, p.Order,
            p.ShowPropagations, p.ShowSwap, p.ShowWishlist, p.ShowStories, p.Searchable,
            p.Language, p.SwapRequests, p.SwapContact, p.TimeZone, p.CreatedAt, p.UpdatedAt, null);

        public static ResolvedPage From(FilteredPublicPage p) => new(
            p.CollectionId, p.Token, null, p.Title, p.Line, p.Layout, p.Order,
            p.ShowPropagations, false, false, p.ShowStories, p.Searchable,
            p.Language, false, null, p.TimeZone, p.CreatedAt, p.UpdatedAt, p.Filter);
    }

    private sealed record Live(ResolvedPage Page, string Address, ShareOptions Options, HttpContext Http, TimeZoneInfo Zone, CultureInfo Culture)
    {
        public PublicPageSettings Settings => new(
            Page.Title, Page.Line, Page.Layout, Page.Order, Page.ShowPropagations, Page.ShowSwap, Page.ShowWishlist, Page.ShowStories, Page.Filter);

        /// <summary>The start of the paths, with the address as it was asked for.</summary>
        public string LinkPrefix => Options.IsShareHost(Http.Request.Host.Host) ? $"/{Address}" : $"{SharePageEndpoints.Prefix}/{Address}";

        public string RootUrl => Page.Name is null ? Options.UrlOf(Page.Token) : Options.NamedUrlOf(Page.Name);

        /// <summary>The address of a path on this page, the way it was asked for, so a token visit stays on the token.</summary>
        public string Url(string path) => (Address.StartsWith('@') && Page.Name is not null ? Options.NamedUrlOf(Page.Name) : Options.UrlOf(Address)) + path;

        public string? Canonical(string path) => Page.Name is null ? null : Options.NamedUrlOf(Page.Name) + path;
    }

    // The page, or the small page that says it isn't there (404) or was turned off (410)
    private static async Task<(Live? Live, IResult? Failure)> ResolveAsync(HttpContext http, StiklingDbContext db, ShareOptions options, string address)
    {
        http.Response.Headers.CacheControl = "no-cache";

        ResolvedPage? page;
        if (address.StartsWith('@'))
        {
            var name = PublicPageRules.NormalizeName(address);
            if (name is null || PublicPageRules.CheckName(name) is not null)
                return (null, SharePageEndpoints.Gone(StatusCodes.Status404NotFound));

            var whole = await db.PublicPages.AsNoTracking().SingleOrDefaultAsync(p => p.Name == name && p.TurnedOffAt == null, http.RequestAborted);
            if (whole is null)
            {
                // A name given up stays given up, so its address says "turned off" and never "not here"
                var hash = PublicPageRules.NameHash(name);
                var retired = await db.PublicPageNames.AnyAsync(n => n.NameHash == hash, http.RequestAborted);
                return (null, SharePageEndpoints.Gone(retired ? StatusCodes.Status410Gone : StatusCodes.Status404NotFound));
            }
            page = ResolvedPage.From(whole);
        }
        else
        {
            // A token is 22 characters, so anything much longer is somebody trying things
            if (address.Length > 40)
                return (null, SharePageEndpoints.Gone(StatusCodes.Status404NotFound));

            var whole = await db.PublicPages.AsNoTracking().SingleOrDefaultAsync(p => p.Token == address, http.RequestAborted);
            if (whole is not null)
            {
                if (whole.TurnedOffAt is not null)
                    return (null, SharePageEndpoints.Gone(StatusCodes.Status410Gone));
                page = ResolvedPage.From(whole);
            }
            else
            {
                var filtered = await db.FilteredPublicPages.AsNoTracking().SingleOrDefaultAsync(p => p.Token == address, http.RequestAborted);
                if (filtered is null)
                    return (null, SharePageEndpoints.Gone(StatusCodes.Status404NotFound));
                if (filtered.TurnedOffAt is not null)
                    return (null, SharePageEndpoints.Gone(StatusCodes.Status410Gone));
                page = ResolvedPage.From(filtered);
            }
        }

        if (page.Searchable)
            http.Response.Headers.Remove("X-Robots-Tag");

        var zone = page.TimeZone is not null && TimeZoneInfo.TryFindSystemTimeZoneById(page.TimeZone, out var found) ? found : TimeZoneInfo.Utc;

        // The address as the page knows it, never as it was typed, so whatever else was in the request
        // (spaces SQL Server ignores, capitals in a name) never ends up in a link on the page
        var canonical = address.StartsWith('@') && page.Name is not null ? $"@{page.Name}" : page.Token;
        return (new Live(page, canonical, options, http, zone, CultureOf(page.Language)), null);
    }

    private static CultureInfo CultureOf(string language)
    {
        try
        {
            return CultureInfo.GetCultureInfo(language == "da" ? "da" : "en-GB");
        }
        catch (CultureNotFoundException)
        {
            return CultureInfo.InvariantCulture;
        }
    }

    // RazorComponentResult runs after the handler has returned, so the culture set while the handler ran is gone by then.
    // It is put back afterwards, so nothing later in the request runs in the page's language
    private sealed class InCulture(IResult inner, CultureInfo culture) : IResult
    {
        public async Task ExecuteAsync(HttpContext httpContext)
        {
            using (Speak(culture))
                await inner.ExecuteAsync(httpContext);
        }
    }

    /// <summary>Works in the page's language until the result is disposed, which puts the culture from before back.</summary>
    private static SpokenCulture Speak(CultureInfo culture)
    {
        var before = new SpokenCulture(CultureInfo.CurrentCulture, CultureInfo.CurrentUICulture);
        CultureInfo.CurrentCulture = culture;
        CultureInfo.CurrentUICulture = culture;
        return before;
    }

    private sealed class SpokenCulture(CultureInfo culture, CultureInfo uiCulture) : IDisposable
    {
        public void Dispose()
        {
            CultureInfo.CurrentCulture = culture;
            CultureInfo.CurrentUICulture = uiCulture;
        }
    }

    private static IResult Written<T>(CultureInfo culture, object parameters) where T : Microsoft.AspNetCore.Components.IComponent =>
        new InCulture(new RazorComponentResult<T>(parameters), culture);

    // Records

    // What the pages of one collection are made from
    private sealed record Records(List<Plant> Plants, List<Propagation> Propagations, List<Wish> Wishes, List<Promise> Promises);

    private static Task<List<T>> AllAsync<T>(StiklingDbContext db, Guid collectionId, string kind, CancellationToken cancellationToken) where T : Entity =>
        LiveAsync<T>(db.Records.Where(r => r.CollectionId == collectionId && r.Kind == kind), cancellationToken);

    private static async Task<List<T>> LiveAsync<T>(IQueryable<SyncedRecord> records, CancellationToken cancellationToken) where T : Entity
    {
        var rows = await records.AsNoTracking()
            .Where(r => r.DeletedAt == null)
            .Select(r => r.Data)
            .ToListAsync(cancellationToken);
        return rows.Select(SentRecord.Read<T>).OfType<T>().Where(r => !r.IsDeleted).ToList();
    }

    // A kind that none of these pages shows isn't read. A page takes nothing from a kind it doesn't show
    private static async Task<Records> RecordsAsync(
        StiklingDbContext db, Guid collectionId, IReadOnlyList<PublicPageSettings> pages, CancellationToken cancellationToken)
    {
        var shown = pages.Select(p => p.Effective).ToList();
        var plants = await AllAsync<Plant>(db, collectionId, "plants", cancellationToken);
        var propagations = shown.Any(s => s.ShowPropagations || s.ShowSwap)
            ? await AllAsync<Propagation>(db, collectionId, "propagations", cancellationToken)
            : [];
        var wishes = shown.Any(s => s.ShowWishlist) ? await AllAsync<Wish>(db, collectionId, "wishes", cancellationToken) : [];
        // What is promised to someone only takes things off what is up for swap. Names and prices never leave here
        var promises = shown.Any(s => s.ShowSwap || s.Filter?.Kind == PublicPageFilterKind.Swap)
            ? await AllAsync<Promise>(db, collectionId, RecordKinds.Promises.Name, cancellationToken)
            : [];
        return new Records(plants, propagations, wishes, promises);
    }

    private static PublicSubjects SubjectsOf(PublicPageSettings settings, Records records) =>
        PublicCollectionPage.Subjects(settings, records.Plants, records.Propagations, records.Wishes, records.Promises);

    private static async Task<PublicSubjects> SubjectsAsync(StiklingDbContext db, Live live, CancellationToken cancellationToken) =>
        SubjectsOf(live.Settings, await RecordsAsync(db, live.Page.CollectionId, [live.Settings], cancellationToken));

    /// <summary>
    /// The photos of these subjects, found in SQL so the page doesn't read the whole collection, and
    /// only those whose image has reached the server.
    /// </summary>
    private static async Task<List<Photo>> PhotosOfAsync(
        StiklingDbContext db, Guid collectionId, IReadOnlyCollection<Guid> subjectIds, CancellationToken cancellationToken)
    {
        if (subjectIds.Count == 0)
            return [];

        // By the indexed SubjectId column, so the JSON of the collection's photos is never scanned
        var ids = subjectIds.Select(id => (Guid?)id).ToList();
        var rows = await db.Records.AsNoTracking()
            .Where(r => r.CollectionId == collectionId && r.Kind == SyncKinds.Photos && r.DeletedAt == null && ids.Contains(r.SubjectId)
                && db.PhotoImages.Any(i => i.CollectionId == collectionId && i.PhotoId == r.Id && i.Size == PhotoSize.Full))
            .Select(r => r.Data)
            .ToListAsync(cancellationToken);
        return rows.Select(SentRecord.Read<Photo>).OfType<Photo>().Where(p => !p.IsDeleted).ToList();
    }

    // The photos that have a small image. The others show the full one.
    private static async Task<HashSet<Guid>> ThumbnailsAsync(
        StiklingDbContext db, Guid collectionId, IEnumerable<Guid> photoIds, CancellationToken cancellationToken)
    {
        var wanted = photoIds.Distinct().ToList();
        if (wanted.Count == 0)
            return [];
        var there = await db.PhotoImages.AsNoTracking()
            .Where(i => i.CollectionId == collectionId && i.Size == PhotoSize.Thumbnail && wanted.Contains(i.PhotoId))
            .Select(i => i.PhotoId)
            .ToListAsync(cancellationToken);
        return there.ToHashSet();
    }

    private static PublicPageContext ContextFor(Live live, string title, string path, DateTimeOffset updated, IReadOnlyList<PublicPartLink> links, HashSet<Guid> thumbnails) =>
        new(live.Page.Language, title, live.LinkPrefix, live.Url(path), live.RootUrl, live.Canonical(path), live.Page.Searchable,
            SharePageEndpoints.DayIn(updated, live.Zone), live.Page.Layout, live.Page.ShowStories, links, thumbnails,
            $"{live.Options.AppUrl.TrimEnd('/')}/compare/{live.Address}",
            ShownContact(live.Page));

    // A contact saved before the rules were tightened is left as it is, but not shown unless it still passes them
    private static string? ShownContact(ResolvedPage page) =>
        page.SwapRequests && page.SwapContact is { } contact && PublicPageRules.IsContact(contact) ? contact : null;

    // The front page

    internal static async Task<IResult> FrontAsync(HttpContext http, StiklingDbContext db, ShareOptions options, string address, TimeProvider clock)
    {
        var (live, failure) = await ResolveAsync(http, db, options, address);
        if (live is null)
            return failure!;
        using var speaking = Speak(live.Culture);

        var subjects = await SubjectsAsync(db, live, http.RequestAborted);
        var photos = await PhotosOfAsync(db, live.Page.CollectionId, PublicCollectionPage.FrontIds(subjects), http.RequestAborted);
        var model = PublicCollectionPage.Front(subjects, photos, live.Page.UpdatedAt);
        var covers = model.Parts.SelectMany(p => p.Tiles).Select(t => t.Cover?.Id).OfType<Guid>().ToList();
        var thumbnails = await ThumbnailsAsync(db, live.Page.CollectionId, covers, http.RequestAborted);

        var context = ContextFor(live, model.Title, "", model.Updated, PublicCollectionPage.Links(subjects), thumbnails);
        return Written<PublicPageView>(live.Culture, new { Page = model, Context = context });
    }

    // A part, a numbered page at a time

    private static async Task<IResult> PartAsync(
        HttpContext http, StiklingDbContext db, ShareOptions options, string address, PublicPartKind kind, string segment, TimeProvider clock)
    {
        var (live, failure) = await ResolveAsync(http, db, options, address);
        if (live is null)
            return failure!;
        using var speaking = Speak(live.Culture);

        var number = 1;
        if (http.Request.Query.TryGetValue("page", out var asked) && !int.TryParse(asked.ToString(), NumberStyles.None, CultureInfo.InvariantCulture, out number))
            return SharePageEndpoints.Gone(StatusCodes.Status404NotFound);

        var subjects = await SubjectsAsync(db, live, http.RequestAborted);
        var photos = await PhotosOfAsync(db, live.Page.CollectionId, PublicCollectionPage.PartIds(subjects, kind, number), http.RequestAborted);
        if (PublicCollectionPage.Part(subjects, kind, number, photos) is not { } part)
            return SharePageEndpoints.Gone(StatusCodes.Status404NotFound);

        var covers = part.Tiles.Select(t => t.Cover?.Id).OfType<Guid>().ToList();
        var thumbnails = await ThumbnailsAsync(db, live.Page.CollectionId, covers, http.RequestAborted);
        var title = PublicCollectionPage.TitleOf(live.Settings);
        var updated = new[] { live.Page.UpdatedAt }
            .Concat(subjects.SubjectsOf(kind).Select(s => s.UpdatedAt))
            .Concat(subjects.Wishlist.Select(l => l.UpdatedAt))
            .Max();

        var path = $"/{segment}" + (number > 1 ? $"?page={number}" : "");
        var context = ContextFor(live, title, path, updated, PublicCollectionPage.Links(subjects), thumbnails);
        return Written<PublicPartView>(live.Culture, new { Part = part, Context = context, Segment = segment });
    }

    // The page as a friend's list, for comparing with one's own. Only what the page itself shows.

    private static async Task<IResult> CompareAsync(HttpContext http, StiklingDbContext db, ShareOptions options, string address)
    {
        var (live, failure) = await ResolveAsync(http, db, options, address);
        if (live is null)
            return failure!;
        using var speaking = Speak(live.Culture);

        var subjects = await SubjectsAsync(db, live, http.RequestAborted);
        var photos = await PhotosOfAsync(db, live.Page.CollectionId, PublicCollectionPage.CompareIds(subjects), http.RequestAborted);
        var list = PublicCollectionPage.ForCompare(subjects, photos, live.Page.SwapRequests, ShownContact(live.Page))
            with { Title = PublicCollectionPage.TitleOf(live.Settings) };

        var covers = list.Plants.Select(p => p.Cover?.Id).OfType<Guid>().Distinct().ToList();
        var thumbnails = await ThumbnailsAsync(db, live.Page.CollectionId, covers, http.RequestAborted);
        var urls = covers.ToDictionary(id => id, id => live.Url($"/photos/{id}/{(thumbnails.Contains(id) ? "thumb" : "full")}"));

        return Results.Ok(new FriendPageResponse(list, live.Address, urls));
    }

    // A story: what a plant's or a cutting's page shows, for a collection that has stories on

    private static async Task<IResult> StoryAsync(
        HttpContext http, StiklingDbContext db, ShareOptions options, string address, Guid id, SubjectType type, TimeProvider clock)
    {
        var (live, failure) = await ResolveAsync(http, db, options, address);
        if (live is null)
            return failure!;
        using var speaking = Speak(live.Culture);

        var settings = live.Settings.Effective;
        if (!settings.ShowStories)
            return SharePageEndpoints.Gone(StatusCodes.Status404NotFound);

        var collectionId = live.Page.CollectionId;
        var today = SharePageEndpoints.DayIn(clock.GetUtcNow(), live.Zone);
        SharePageModel? story;

        if (type == SubjectType.Plant)
        {
            var plant = await SharePageEndpoints.OneAsync<Plant>(db, collectionId, "plants", id, http.RequestAborted);
            if (plant is null)
                return SharePageEndpoints.Gone(StatusCodes.Status404NotFound);

            var parent = plant.ParentPlantId is { } parentId ? await SharePageEndpoints.OneAsync<Plant>(db, collectionId, "plants", parentId, http.RequestAborted) : null;
            var from = plant.FromPropagationId is { } fromId ? await SharePageEndpoints.OneAsync<Propagation>(db, collectionId, "propagations", fromId, http.RequestAborted) : null;
            var taken = await LiveAsync<Propagation>(db.Records.Where(r =>
                r.CollectionId == collectionId && r.Kind == "propagations" && r.ParentPlantId == plant.Id), http.RequestAborted);
            var (photos, entries, received) = await HistoryOfAsync(db, collectionId, plant.Id, from?.Id, http.RequestAborted);

            story = PublicCollectionPage.PlantStory(settings, plant, parent, from, taken, photos, entries, received, live.Zone, today);
        }
        else
        {
            var propagation = await SharePageEndpoints.OneAsync<Propagation>(db, collectionId, "propagations", id, http.RequestAborted);
            if (propagation is null)
                return SharePageEndpoints.Gone(StatusCodes.Status404NotFound);

            var parent = propagation.ParentPlantId is { } parentId ? await SharePageEndpoints.OneAsync<Plant>(db, collectionId, "plants", parentId, http.RequestAborted) : null;
            var (photos, entries, received) = await HistoryOfAsync(db, collectionId, propagation.Id, null, http.RequestAborted);

            story = PublicCollectionPage.PropagationStory(settings, propagation, parent, photos, entries, received, live.Zone, today);
        }

        if (story is null)
            return SharePageEndpoints.Gone(StatusCodes.Status404NotFound);

        var shown = story.Items.SelectMany(i => i.Photos).Select(p => p.Id).ToList();
        var thumbnails = await ThumbnailsAsync(db, collectionId, shown, http.RequestAborted);
        var title = PublicCollectionPage.TitleOf(live.Settings);
        var segment = type == SubjectType.Plant ? "plants" : "cuttings";
        var context = ContextFor(live, title, $"/{segment}/{id}", story.Updated, [], thumbnails);
        return Written<PublicStoryView>(live.Culture, new { Story = story, Context = context });
    }

    // The subject's photos, entries and received histories, and the same of the propagation it came from
    private static async Task<(List<Photo> Photos, List<TimelineEntry> Entries, List<ReceivedHistory> Received)> HistoryOfAsync(
        StiklingDbContext db, Guid collectionId, Guid subjectId, Guid? fromId, CancellationToken cancellationToken)
    {
        var photos = await SharePageEndpoints.ByPropertyAsync<Photo>(db, collectionId, SyncKinds.Photos, "subjectId", subjectId, cancellationToken);
        var entries = await SharePageEndpoints.ByPropertyAsync<TimelineEntry>(db, collectionId, "timeline", "subjectId", subjectId, cancellationToken);
        var received = await SharePageEndpoints.ByPropertyAsync<ReceivedHistory>(db, collectionId, "receivedHistories", "subjectId", subjectId, cancellationToken);
        if (fromId is { } from)
        {
            photos.AddRange(await SharePageEndpoints.ByPropertyAsync<Photo>(db, collectionId, SyncKinds.Photos, "subjectId", from, cancellationToken));
            entries.AddRange(await SharePageEndpoints.ByPropertyAsync<TimelineEntry>(db, collectionId, "timeline", "subjectId", from, cancellationToken));
            received.AddRange(await SharePageEndpoints.ByPropertyAsync<ReceivedHistory>(db, collectionId, "receivedHistories", "subjectId", from, cancellationToken));
        }
        return (await SharePageEndpoints.WithImagesAsync(db, collectionId, photos, cancellationToken), entries, received);
    }

    // Photos

    internal static async Task<IResult> PhotoAsync(HttpContext http, StiklingDbContext db, PhotoStorage storage, string address, Guid photoId, string size)
    {
        // The options aren't needed to find the page, only to write its addresses
        var (live, failure) = await ResolveAsync(http, db, http.RequestServices.GetRequiredService<IOptions<ShareOptions>>().Value, address);
        if (live is null)
            return failure!;
        // Images are not pages, so they are cached
        http.Response.Headers.Remove("Cache-Control");

        if (PhotoEndpoints.ParseSize(size) is not { } which)
            return Results.NotFound();

        // The photo, the plant or propagation it is of, and its image, in one query. Each is found by its whole
        // key, so there is at most one of it. Nothing here is kept for the next request, so a page turned off
        // or a photo hidden or deleted is gone from the next one on
        var collectionId = live.Page.CollectionId;
        var found = await (
            from r in db.Records.AsNoTracking()
            where r.CollectionId == collectionId && r.Kind == SyncKinds.Photos && r.Id == photoId && r.DeletedAt == null
            from plantRow in db.Records
                .Where(p => p.CollectionId == collectionId && p.Kind == "plants" && p.Id == r.SubjectId && p.DeletedAt == null).DefaultIfEmpty()
            from propagationRow in db.Records
                .Where(p => p.CollectionId == collectionId && p.Kind == "propagations" && p.Id == r.SubjectId && p.DeletedAt == null).DefaultIfEmpty()
            from imageRow in db.PhotoImages
                .Where(i => i.CollectionId == collectionId && i.PhotoId == photoId && i.Size == which).DefaultIfEmpty()
            select new
            {
                Photo = r.Data,
                Plant = plantRow == null ? null : plantRow.Data,
                Propagation = propagationRow == null ? null : propagationRow.Data,
                HasImage = imageRow != null,
                BlobName = imageRow == null ? null : imageRow.BlobName,
                HasFull = db.PhotoImages.Any(i => i.CollectionId == collectionId && i.PhotoId == photoId && i.Size == PhotoSize.Full),
            }).SingleOrDefaultAsync(http.RequestAborted);
        if (found is not { HasImage: true } || SentRecord.Read<Photo>(found.Photo) is not { } photo || !PublicCollectionPage.ShowsPhoto(photo))
            return Results.NotFound();

        var plant = photo.SubjectType == SubjectType.Plant ? LiveOne<Plant>(found.Plant) : null;
        var propagation = photo.SubjectType == SubjectType.Propagation ? LiveOne<Propagation>(found.Propagation) : null;
        if (plant is null && propagation is null)
            return Results.NotFound();
        if (!await ServesAsync(db, live, photo, plant, propagation, found.HasFull, http.RequestAborted))
            return Results.NotFound();

        var image = await PhotoEndpoints.ImageInAsync(storage, found.BlobName ?? PhotoStorage.LegacyBlobName(collectionId, photoId, which), http.RequestAborted);
        if (image is not IStatusCodeHttpResult { StatusCode: StatusCodes.Status404NotFound })
        {
            http.Response.Headers.CacheControl = "public, max-age=300";
            http.Response.Headers.Append("Vary", "Origin");
        }
        return image;
    }

    private static T? LiveOne<T>(string? data) where T : Entity =>
        data is not null && SentRecord.Read<T>(data) is { IsDeleted: false } record ? record : null;

    /// <summary>
    /// Whether the page shows this photo, by <see cref="PublicCollectionPage.ServesPhoto"/>. The subject's other
    /// photos and the plants potted up from it can only add a reason to serve it, so they are left out at first,
    /// and only read when the answer depends on them.
    /// </summary>
    /// <param name="hasFull">Whether the photo's full image is on the server. Without it the photo is never a cover.</param>
    private static async Task<bool> ServesAsync(StiklingDbContext db, Live live, Photo photo, Plant? plant, Propagation? propagation, bool hasFull, CancellationToken cancellationToken)
    {
        bool Serves(IReadOnlyCollection<Photo> own, IReadOnlyCollection<Plant> pottedUp) =>
            PublicCollectionPage.ServesPhoto(live.Settings, photo, plant, propagation, own, pottedUp, live.Zone);

        // On a story
        if (Serves([], []))
            return true;

        // The cover of a tile. If it wouldn't be that as the only photo, it isn't among the others either, and the
        // cover the owner chose is the cover whatever the others are. Otherwise the cover is the newest of them
        if (hasFull && Serves([photo], [])
            && ((plant?.CoverPhotoId ?? propagation?.CoverPhotoId) == photo.Id
                || Serves(await PhotosOfAsync(db, live.Page.CollectionId, [photo.SubjectId], cancellationToken), [])))
            return true;

        // The rooting a plant with a story was potted up from
        return propagation is not null && live.Settings.Effective.ShowStories
            && Serves([], await LiveAsync<Plant>(db.Records.Where(r =>
                r.CollectionId == live.Page.CollectionId && r.Kind == "plants" && r.FromPropagationId == propagation.Id), cancellationToken));
    }

    // The sitemap: the pages that asked to be listed, with their parts and, with stories on, every story

    // The last sitemap built and when. A class, so a request reads the text and the time of one build
    // together, and the gate lets one request build it while the rest wait for it
    private sealed record KeptSitemap(string Xml, DateTimeOffset At);

    private static volatile KeptSitemap? sitemap;
    private static readonly SemaphoreSlim sitemapBuilding = new(1, 1);

    private static async Task<string> SitemapAsync(StiklingDbContext db, ShareOptions options, CancellationToken cancellationToken)
    {
        XNamespace ns = "http://www.sitemaps.org/schemas/sitemap/0.9";
        var urlset = new XElement(ns + "urlset");
        var count = 0;

        void Add(string url, DateTimeOffset modified)
        {
            if (count >= MaxSitemapUrls)
                return;
            count++;
            urlset.Add(new XElement(ns + "url", new XElement(ns + "loc", url), new XElement(ns + "lastmod", modified.UtcDateTime.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture))));
        }

        var wholePages = await db.PublicPages.AsNoTracking()
            .Where(p => p.TurnedOffAt == null && p.Searchable)
            .ToListAsync(cancellationToken);
        var filteredPages = await db.FilteredPublicPages.AsNoTracking()
            .Where(p => p.TurnedOffAt == null && p.Searchable)
            .ToListAsync(cancellationToken);
        var pages = wholePages.Select(ResolvedPage.From)
            .Concat(filteredPages.Select(ResolvedPage.From))
            .OrderBy(p => p.CreatedAt)
            .ToList();

        // A collection can have many pages, so its records are read once for all of them. One collection at a
        // time, so no more than that is held in memory
        foreach (var collection in pages.GroupBy(p => p.CollectionId))
        {
            if (count >= MaxSitemapUrls)
                break;

            var lives = collection
                .Select(p => new Live(p, p.Name is null ? p.Token : $"@{p.Name}", options, null!, TimeZoneInfo.Utc, CultureInfo.InvariantCulture))
                .ToList();
            var records = await RecordsAsync(db, collection.Key, [.. lives.Select(l => l.Settings)], cancellationToken);

            // A genus page is only given its own genus, so the whole collection isn't gone through for each one
            var plantsOfGenus = records.Plants.ToLookup(p => PlantNames.Genus(p.Genus) ?? "", StringComparer.OrdinalIgnoreCase);
            var cuttingsOfGenus = records.Propagations.ToLookup(p => PlantNames.Genus(p.Genus) ?? "", StringComparer.OrdinalIgnoreCase);

            foreach (var live in lives)
            {
                if (count >= MaxSitemapUrls)
                    break;

                var subjects = SubjectsOf(live.Settings, live.Page.Filter is { Kind: PublicPageFilterKind.Genus, Value: { } genus }
                    ? records with { Plants = [.. plantsOfGenus[genus.Trim()]], Propagations = [.. cuttingsOfGenus[genus.Trim()]] }
                    : records);
                var root = live.RootUrl;
                var modified = subjects.Plants.Concat(subjects.Cuttings).Concat(subjects.Swap).Select(s => s.UpdatedAt)
                    .Concat(subjects.Wishlist.Select(l => l.UpdatedAt)).Append(live.Page.UpdatedAt).Max();

                Add(root, modified);
                foreach (var (segment, kind) in new[]
                {
                    ("plants", PublicPartKind.Plants), ("cuttings", PublicPartKind.Cuttings),
                    ("swap", PublicPartKind.Swap), ("wishlist", PublicPartKind.Wishlist),
                })
                {
                    if (!subjects.IsOn(kind) || (kind != PublicPartKind.Plants && subjects.Total(kind) == 0))
                        continue;
                    var perPage = kind == PublicPartKind.Wishlist ? PublicPageRules.LinesPerPage : PublicPageRules.TilesPerPage;
                    var pageCount = Math.Max(1, (subjects.Total(kind) + perPage - 1) / perPage);
                    for (var n = 1; n <= pageCount; n++)
                        Add($"{root}/{segment}" + (n > 1 ? $"?page={n}" : ""), modified);
                }

                if (live.Page.ShowStories)
                {
                    foreach (var plant in subjects.Plants)
                        Add($"{root}/plants/{plant.Id}", plant.UpdatedAt);
                    foreach (var cutting in subjects.Cuttings)
                        Add($"{root}/cuttings/{cutting.Id}", cutting.UpdatedAt);
                }
            }
        }

        return new XDocument(new XDeclaration("1.0", "utf-8", null), urlset).Declaration + "\n" + urlset;
    }
}
