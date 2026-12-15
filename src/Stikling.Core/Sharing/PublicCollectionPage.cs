using System.Globalization;
using Stikling.Core.Compare;
using Stikling.Core.Examples;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Promises;
using Stikling.Core.Text;
using Stikling.Core.Timeline;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Sharing;

/// <summary>
/// What the owner has set the public collection page to show. With a <paramref name="Filter"/> it is a page
/// for part of the collection, which never has the swap or wishlist part, and has no cuttings for a tag.
/// </summary>
public sealed record PublicPageSettings(
    string? Title,
    string? Line,
    PublicPageLayout Layout,
    PublicPageOrder Order,
    bool ShowPropagations,
    bool ShowSwap,
    bool ShowWishlist,
    bool ShowStories,
    PublicPageFilter? Filter = null)
{
    /// <summary>The settings as the page follows them: a page for part of the collection turns off what it can't have.</summary>
    public PublicPageSettings Effective => Filter is not { } filter ? this : this with
    {
        ShowSwap = false,
        ShowWishlist = false,
        ShowPropagations = ShowPropagations && filter.HasCuttings
    };
}

/// <summary>The parts of the page.</summary>
public enum PublicPartKind
{
    Plants,
    Cuttings,
    Swap,
    Wishlist
}

/// <summary>A plant or a cutting on the page: its name, and its cover photo when it has one.</summary>
/// <param name="Latin">Genus and species, set in italic under the name. Null when the name already is the botanical name.</param>
/// <param name="Cultivar">The cultivar without its quotes.</param>
/// <param name="Caption">What goes under the name, like "3 · rooted" or "Up for swap".</param>
public sealed record PublicTile(
    Guid Id,
    SubjectType Type,
    string Name,
    string? Latin,
    string? Cultivar,
    SharePhoto? Cover,
    string? Caption = null);

/// <summary>One part of the front page.</summary>
/// <param name="Total">How many there are in all, also when the front page carries only some of them.</param>
public sealed record PublicPart(PublicPartKind Kind, int Total, IReadOnlyList<PublicTile> Tiles, IReadOnlyList<string> Lines);

/// <summary>Everything the front page says.</summary>
/// <param name="Updated">The newest change among what is shown.</param>
/// <param name="Image">The first plant's cover, for the preview of a link to the page.</param>
public sealed record PublicPageModel(
    string Title,
    string? Line,
    int PlantCount,
    int PropagationCount,
    IReadOnlyList<PublicPart> Parts,
    DateTimeOffset Updated,
    SharePhoto? Image);

/// <summary>A link to a part's page, for the link bar of the photo wall.</summary>
public sealed record PublicPartLink(PublicPartKind Kind, int Total);

/// <summary>One numbered page of one part.</summary>
public sealed record PublicPartPage(
    PublicPartKind Kind,
    int Total,
    int Page,
    int PageCount,
    IReadOnlyList<PublicTile> Tiles,
    IReadOnlyList<string> Lines);

/// <summary>A plant or a cutting that shows on the page, before its cover is looked for.</summary>
public sealed record PublicSubject(
    Guid Id,
    SubjectType Type,
    string Name,
    string? Latin,
    string? Cultivar,
    Guid? CoverPhotoId,
    DateTimeOffset UpdatedAt,
    string? Caption = null,
    string? NameGenus = null,
    string? NameSpecies = null,
    string? NameCultivar = null,
    SpareMark? Mark = null,
    int SpareCount = 0,
    PropagationStage? Stage = null);

/// <summary>A line of the wishlist on the page. The name parts are only set when the wish has a genus.</summary>
public sealed record PublicLine(string Text, DateTimeOffset UpdatedAt, string? Genus = null, string? Species = null, string? Cultivar = null);

/// <summary>
/// What shows on the page, in the order it is shown, with no photos yet. Parts that are off are empty.
/// </summary>
public sealed record PublicSubjects(
    PublicPageSettings Settings,
    IReadOnlyList<PublicSubject> Plants,
    IReadOnlyList<PublicSubject> Cuttings,
    IReadOnlyList<PublicSubject> Swap,
    IReadOnlyList<PublicLine> Wishlist)
{
    /// <summary>Plants always show. The others show when they are switched on.</summary>
    public bool IsOn(PublicPartKind kind) => kind switch
    {
        PublicPartKind.Plants => true,
        PublicPartKind.Cuttings => Settings.ShowPropagations,
        PublicPartKind.Swap => Settings.ShowSwap,
        _ => Settings.ShowWishlist
    };

    public int Total(PublicPartKind kind) => kind switch
    {
        PublicPartKind.Plants => Plants.Count,
        PublicPartKind.Cuttings => Cuttings.Count,
        PublicPartKind.Swap => Swap.Count,
        _ => Wishlist.Count
    };

    /// <summary>The plants and cuttings of a part, in order. The wishlist has none, only lines.</summary>
    public IReadOnlyList<PublicSubject> SubjectsOf(PublicPartKind kind) => kind switch
    {
        PublicPartKind.Plants => Plants,
        PublicPartKind.Cuttings => Cuttings,
        PublicPartKind.Swap => Swap,
        _ => []
    };
}

/// <summary>
/// Decides what the public collection page shows. The page is open to anyone with its address, so
/// everything is left out unless it is said here that it is shown. Rooms, prices, where a plant came
/// from, tags, pots, care, notes and plants that died or left are never on it, and a wish is only
/// its name. This is the one place that says it: the API finds the records and writes the HTML.
/// </summary>
public static class PublicCollectionPage
{
    // The name parts of a card don't depend on the day, so any day will do
    private static readonly DateOnly AnyDay = new(2000, 1, 1);

    /// <summary>
    /// A plant is on the page when it is in the collection as a plant of its own and not hidden. A plant
    /// potted in with another or living with someone else never is, and nor are the example plants.
    /// </summary>
    public static bool ShowsPlant(Plant plant) => CouldShowPlant(plant) && !plant.HiddenFromPublicPage;

    /// <summary>A cutting is on the page when it is still going and not hidden. This ignores whether the Cuttings part is on.</summary>
    public static bool ShowsPropagation(Propagation propagation) => CouldShowPropagation(propagation) && !propagation.HiddenFromPublicPage;

    /// <summary>A photo is on the page when it is of the plant itself and not hidden. Whether its image is on the server is for the API to check.</summary>
    public static bool ShowsPhoto(Photo photo) => CouldShowPhoto(photo) && !photo.HiddenFromPublicPage;

    /// <summary>Whether a plant is in the part of the collection the filter picks. Every plant is when there is no filter.</summary>
    public static bool Matches(PublicPageFilter? filter, Plant plant) => filter?.Kind switch
    {
        null => true,
        PublicPageFilterKind.Genus => SameName(PlantNames.Genus(plant.Genus), filter.Value),
        PublicPageFilterKind.Tag => PlantTags.Has(plant, filter.Value),
        PublicPageFilterKind.Swap => plant.IsOffered,
        _ => false
    };

    /// <summary>Whether a cutting is in the part of the collection the filter picks. A tag is only on plants, so no cutting is.</summary>
    public static bool Matches(PublicPageFilter? filter, Propagation propagation) => filter?.Kind switch
    {
        null => true,
        PublicPageFilterKind.Genus => SameName(PlantNames.Genus(propagation.Genus), filter.Value),
        PublicPageFilterKind.Swap => propagation.SpareAvailable > 0,
        _ => false
    };

    private static bool SameName(string? a, string? b) => a is not null && string.Equals(a, b?.Trim(), StringComparison.OrdinalIgnoreCase);

    /// <summary>Whether this page shows the plant: it shows on public pages and is in the page's part of the collection.</summary>
    public static bool Shows(PublicPageSettings settings, Plant plant) => ShowsPlant(plant) && Matches(settings.Filter, plant);

    /// <summary>Whether this page shows the cutting, leaving aside whether its Cuttings part is on.</summary>
    public static bool Shows(PublicPageSettings settings, Propagation propagation) => ShowsPropagation(propagation) && Matches(settings.Filter, propagation);

    /// <summary>Whether the page could show the plant if it were not hidden. The app lists these for the owner to hide.</summary>
    public static bool CouldShowPlant(Plant plant) =>
        !plant.IsDeleted && plant.InCollection && !ExampleFamily.PlantIds.Contains(plant.Id);

    /// <summary>Whether the page could show the cutting if it were not hidden.</summary>
    public static bool CouldShowPropagation(Propagation propagation) =>
        !propagation.IsDeleted && propagation.IsActive && !ExampleFamily.PropagationIds.Contains(propagation.Id);

    /// <summary>Whether the page could show the photo if it were not hidden.</summary>
    public static bool CouldShowPhoto(Photo photo) => !photo.IsDeleted && !photo.IsReference;

    /// <summary>The title as it is shown: the cleaned one, or the app's own words.</summary>
    public static string TitleOf(string? title) => ShareLinkRules.Clean(title) ?? Strings.PublicPage.DefaultTitle;

    /// <summary>
    /// The title as it is shown: the cleaned one, else for a page for part of the collection what it shows,
    /// like Hoya or Up for swap, else the app's own words.
    /// </summary>
    public static string TitleOf(PublicPageSettings settings) =>
        ShareLinkRules.Clean(settings.Title) ?? settings.Filter switch
        {
            { Kind: PublicPageFilterKind.Swap } => Strings.PublicPage.PartSwap,
            { Value: { } value } when !string.IsNullOrWhiteSpace(value) => value.Trim(),
            _ => Strings.PublicPage.DefaultTitle
        };

    /// <summary>The part's name, like "Cuttings".</summary>
    public static string PartName(PublicPartKind kind) => kind switch
    {
        PublicPartKind.Plants => Strings.PublicPage.PartPlants,
        PublicPartKind.Cuttings => Strings.PublicPage.PartCuttings,
        PublicPartKind.Swap => Strings.PublicPage.PartSwap,
        _ => Strings.PublicPage.PartWishlist
    };

    /// <summary>"84 plants · 12 cuttings". The cuttings are only counted while that part is on.</summary>
    public static string CountsLine(PublicPageModel page)
    {
        var parts = new List<string> { Plural.Of(page.PlantCount, Strings.PublicPage.Plants_One, Strings.PublicPage.Plants_Other) };
        if (page.PropagationCount > 0)
            parts.Add(Plural.Of(page.PropagationCount, Strings.PublicPage.Cuttings_One, Strings.PublicPage.Cuttings_Other));
        return string.Join(" · ", parts);
    }

    /// <summary>
    /// Works out what shows, in the order it shows. Pass every plant, propagation and wish that isn't
    /// deleted, or all of them: the rules for what shows are applied here.
    /// </summary>
    /// <param name="promises">
    /// What is promised to someone. On what is up for swap, reserved cuttings come off the count, a cutting with
    /// nothing left for anyone else and a whole plant reserved for someone are left out, and who it is for or
    /// what was asked for it is never shown.
    /// </param>
    public static PublicSubjects Subjects(
        PublicPageSettings settings, IEnumerable<Plant> plants, IEnumerable<Propagation> propagations, IEnumerable<Wish> wishes,
        IEnumerable<Promise>? promises = null)
    {
        settings = settings.Effective;
        var shownPlants = plants.Where(p => Shows(settings, p)).ToList();
        var shownPropagations = propagations.Where(p => Shows(settings, p)).ToList();
        var held = (promises ?? []).Where(p => !p.IsDeleted).ToList();
        int Left(Propagation p) => Math.Max(0, p.SpareAvailable - PromiseRules.ReservedCount(held, p.Id));
        bool Reserved(Plant p) => PromiseRules.AnyReserved(held, PromiseOf.Plant, p.Id);

        // A page of what is up for swap says on each tile what is on offer, the way the swap part does, and
        // offers nothing that is already held back for someone
        var forSwap = settings.Filter?.Kind == PublicPageFilterKind.Swap;
        var plantSubjects = forSwap
            ? Order(shownPlants.Where(p => !Reserved(p)).Select(p => (Subject: SwapSubject(p), p.CreatedAt)), settings.Order)
            : Order(shownPlants.Select(p => (Subject: PlantSubject(p), p.CreatedAt)), settings.Order);
        var cuttingSubjects = !settings.ShowPropagations
            ? []
            : forSwap
                ? Order(shownPropagations.Where(p => Left(p) > 0).Select(p => (Subject: SwapSubject(p, Left(p), p.Stage), p.CreatedAt)), settings.Order)
                : Order(shownPropagations.Select(p => (Subject: PropagationSubject(p), p.CreatedAt)), settings.Order);

        // The swap list keeps its own order: cuttings, then plants on request, then plants
        var swap = new List<PublicSubject>();
        if (settings.ShowSwap)
        {
            var list = SwapLists.Build(shownPlants, shownPropagations, held);
            var plantsById = shownPlants.ToDictionary(p => p.Id);
            var propagationsById = shownPropagations.ToDictionary(p => p.Id);
            // The swap page on the device keeps a line everything is reserved from, to say who it is for. A
            // public page only offers what is left for anyone else
            foreach (var line in list.Cuttings.Where(l => l.Count > 0))
            {
                if (line.SubjectId is { } id && propagationsById.TryGetValue(id, out var cutting))
                    swap.Add(SwapSubject(cutting, line.Count, line.Stage ?? cutting.Stage));
            }
            foreach (var lines in new[] { list.OnRequest, list.Plants })
            {
                foreach (var line in lines.Where(l => l.ReservedFor is not { Count: > 0 }))
                {
                    if (line.SubjectId is { } id && plantsById.TryGetValue(id, out var plant) && !Reserved(plant))
                        swap.Add(SwapSubject(plant));
                }
            }
        }

        var wishlist = new List<PublicLine>();
        if (settings.ShowWishlist)
        {
            var open = wishes.Where(w => !w.IsDeleted && !w.IsGot).ToList();
            var ordered = settings.Order == PublicPageOrder.Name
                ? open.OrderBy(w => w.DisplayName, NameComparer).ThenBy(w => w.Id)
                : open.OrderByDescending(w => w.CreatedAt).ThenBy(w => w.Id);
            // Only the name. Never what it would cost, where to find it or the notes.
            wishlist.AddRange(ordered.Select(w => !string.IsNullOrWhiteSpace(w.Genus)
                ? new PublicLine(w.DisplayName, w.UpdatedAt, PlantNames.Genus(w.Genus), PlantNames.Species(w.KnownSpecies), PlantNames.Cultivar(w.Cultivar))
                : new PublicLine(w.DisplayName, w.UpdatedAt)));
        }

        return new PublicSubjects(settings, plantSubjects, cuttingSubjects, swap, wishlist);
    }

    private static StringComparer NameComparer => StringComparer.Create(CultureInfo.CurrentCulture, ignoreCase: true);

    private static IReadOnlyList<PublicSubject> Order(IEnumerable<(PublicSubject Subject, DateTimeOffset CreatedAt)> subjects, PublicPageOrder order) =>
        order == PublicPageOrder.Name
            ? [.. subjects.Select(s => s.Subject).OrderBy(s => s.Name, NameComparer).ThenBy(s => s.Id)]
            : [.. subjects.OrderByDescending(s => s.CreatedAt).ThenBy(s => s.Subject.Id).Select(s => s.Subject)];

    // A cutting on offer, with how many and how far along under its name
    private static PublicSubject SwapSubject(Propagation cutting, int count, PropagationStage stage) =>
        PropagationSubject(cutting) with
        {
            Caption = string.Format(CultureInfo.CurrentCulture, Strings.PublicPage.SwapCuttingCaption, count, SwapLists.StageText(stage)),
            SpareCount = count,
            Stage = stage
        };

    // A plant on offer, with what is offered under its name
    private static PublicSubject SwapSubject(Plant plant) =>
        plant.Spare is { } mark ? PlantSubject(plant) with { Caption = SwapLists.MarkText(mark), Mark = mark } : PlantSubject(plant);

    private static PublicSubject PlantSubject(Plant plant)
    {
        var card = ShareCardText.ForPlant(plant, null, null, [], AnyDay);
        return new PublicSubject(plant.Id, SubjectType.Plant, card.Name, card.Latin, card.Cultivar, plant.CoverPhotoId, plant.UpdatedAt)
            .WithNameParts(plant.Genus, plant.KnownSpecies, plant.Cultivar);
    }

    private static PublicSubject PropagationSubject(Propagation propagation)
    {
        var card = ShareCardText.ForPropagation(propagation, null, AnyDay);
        return new PublicSubject(propagation.Id, SubjectType.Propagation, card.Name, card.Latin, card.Cultivar, propagation.CoverPhotoId, propagation.UpdatedAt)
            .WithNameParts(propagation.Genus, propagation.KnownSpecies, propagation.Cultivar);
    }

    // The botanical name the tile shows, as its parts. Nothing when there is no genus: such a plant is only its name.
    private static PublicSubject WithNameParts(this PublicSubject subject, string? genus, string? species, string? cultivar) =>
        PlantNames.Genus(genus) is not { } g
            ? subject
            : subject with { NameGenus = g, NameSpecies = PlantNames.Species(species), NameCultivar = PlantNames.Cultivar(cultivar) };

    /// <summary>The parts that are on and have something in them, with how many, in the order of the page. Plants always.</summary>
    public static IReadOnlyList<PublicPartLink> Links(PublicSubjects subjects) =>
    [
        .. Enum.GetValues<PublicPartKind>()
            .Where(k => subjects.IsOn(k) && (k == PublicPartKind.Plants || subjects.Total(k) > 0))
            .Select(k => new PublicPartLink(k, subjects.Total(k)))
    ];

    /// <summary>How many tiles of this part the front page carries in this layout.</summary>
    public static int FrontTileCount(PublicPageLayout layout, PublicPartKind kind) => layout switch
    {
        PublicPageLayout.Shelves => PublicPageRules.ShelfTiles,
        PublicPageLayout.LongPage => kind == PublicPartKind.Plants ? PublicPageRules.LongPageTiles : PublicPageRules.ShelfTiles,
        _ => kind == PublicPartKind.Plants ? PublicPageRules.TilesPerPage : 0
    };

    /// <summary>The ids of the plants and cuttings the front page draws, so the API reads only their photos.</summary>
    public static IReadOnlyCollection<Guid> FrontIds(PublicSubjects subjects)
    {
        var ids = new HashSet<Guid>();
        foreach (var kind in new[] { PublicPartKind.Plants, PublicPartKind.Cuttings, PublicPartKind.Swap })
        {
            if (subjects.IsOn(kind))
                ids.UnionWith(subjects.SubjectsOf(kind).Take(FrontTileCount(subjects.Settings.Layout, kind)).Select(s => s.Id));
        }
        return ids;
    }

    /// <summary>The ids of the plants and cuttings on one numbered page of a part.</summary>
    public static IReadOnlyCollection<Guid> PartIds(PublicSubjects subjects, PublicPartKind kind, int page) =>
        // A page past the end reads nothing, and a huge number can't wrap around to the first page
        subjects.IsOn(kind) && page >= 1 && (page == 1 || (long)(page - 1) * PublicPageRules.TilesPerPage < subjects.SubjectsOf(kind).Count)
            ? [.. subjects.SubjectsOf(kind).Skip((page - 1) * PublicPageRules.TilesPerPage).Take(PublicPageRules.TilesPerPage).Select(s => s.Id)]
            : [];

    /// <summary>
    /// The front page. <paramref name="photos"/> are the photos of the subjects in <see cref="FrontIds"/>
    /// that have an image on the server, deleted or hidden or not: the ones that don't show are skipped here.
    /// </summary>
    /// <param name="fallbackUpdated">What "updated" says when nothing is shown.</param>
    public static PublicPageModel Front(PublicSubjects subjects, IEnumerable<Photo> photos, DateTimeOffset fallbackUpdated)
    {
        var settings = subjects.Settings;
        var bySubject = photos.ToLookup(p => p.SubjectId);
        var changes = new List<DateTimeOffset>();
        var parts = new List<PublicPart>();

        foreach (var kind in Enum.GetValues<PublicPartKind>())
        {
            var total = subjects.Total(kind);
            if (!subjects.IsOn(kind) || (total == 0 && kind != PublicPartKind.Plants))
                continue;

            if (kind == PublicPartKind.Wishlist)
            {
                var lines = settings.Layout == PublicPageLayout.PhotoWall
                    ? []
                    : subjects.Wishlist.Take(PublicPageRules.ShelfTiles).ToList();
                changes.AddRange(lines.Select(l => l.UpdatedAt));
                parts.Add(new PublicPart(kind, total, [], [.. lines.Select(l => l.Text)]));
                continue;
            }

            var shown = subjects.SubjectsOf(kind).Take(FrontTileCount(settings.Layout, kind)).ToList();
            var tiles = shown.Select(s => TileOf(s, bySubject, changes)).ToList();
            parts.Add(new PublicPart(kind, total, tiles, []));
        }

        var first = parts.FirstOrDefault(p => p.Kind == PublicPartKind.Plants)?.Tiles.FirstOrDefault();
        return new PublicPageModel(
            TitleOf(settings),
            ShareLinkRules.Clean(settings.Line),
            subjects.Plants.Count,
            subjects.IsOn(PublicPartKind.Cuttings) ? subjects.Cuttings.Count : 0,
            parts,
            changes.Count > 0 ? changes.Max() : fallbackUpdated,
            first?.Cover);
    }

    /// <summary>
    /// One numbered page of a part, counting from 1. Null for a page that isn't there and for a part
    /// that is off. Page 1 of a part with nothing in it is empty rather than missing.
    /// </summary>
    /// <param name="photos">The photos of the subjects in <see cref="PartIds"/> that have an image on the server.</param>
    public static PublicPartPage? Part(PublicSubjects subjects, PublicPartKind kind, int page, IEnumerable<Photo> photos)
    {
        if (!subjects.IsOn(kind))
            return null;

        var total = subjects.Total(kind);
        var perPage = kind == PublicPartKind.Wishlist ? PublicPageRules.LinesPerPage : PublicPageRules.TilesPerPage;
        var pageCount = Math.Max(1, (total + perPage - 1) / perPage);
        if (page < 1 || page > pageCount)
            return null;

        if (kind == PublicPartKind.Wishlist)
        {
            var lines = subjects.Wishlist.Skip((page - 1) * perPage).Take(perPage).Select(l => l.Text).ToList();
            return new PublicPartPage(kind, total, page, pageCount, [], lines);
        }

        var bySubject = photos.ToLookup(p => p.SubjectId);
        var tiles = subjects.SubjectsOf(kind).Skip((page - 1) * perPage).Take(perPage)
            .Select(s => TileOf(s, bySubject, null)).ToList();
        return new PublicPartPage(kind, total, page, pageCount, tiles, []);
    }

    /// <summary>The ids of the plants and cuttings <see cref="ForCompare"/> lists, so the API reads only their photos.</summary>
    public static IReadOnlyCollection<Guid> CompareIds(PublicSubjects subjects) =>
        [.. CompareSubjects(subjects).Select(s => s.Id)];

    // The plants, then the cuttings that are on the page under Cuttings or Swap, each once
    private static List<PublicSubject> CompareSubjects(PublicSubjects subjects)
    {
        var seen = new HashSet<Guid>();
        return [.. subjects.Plants.Concat(subjects.Cuttings).Concat(subjects.Swap).Where(s => seen.Add(s.Id))];
    }

    /// <summary>
    /// What a friend's page says, for comparing with a list of one's own. Only what the page itself shows:
    /// the plants and cuttings with their names and covers, what is spare while the swap part is on, and the
    /// wishes by name while the wishlist part is on. Nothing else is read.
    /// </summary>
    /// <param name="photos">The photos of the subjects in <see cref="CompareIds"/> that have an image on the server.</param>
    /// <param name="swapRequests">Whether the owner is open to swap requests.</param>
    /// <param name="swapContact">The contact link, only passed on when <paramref name="swapRequests"/> is on.</param>
    public static FriendList ForCompare(PublicSubjects subjects, IEnumerable<Photo> photos, bool swapRequests, string? swapContact)
    {
        var bySubject = photos.ToLookup(p => p.SubjectId);
        // What is spare comes from the swap part, or on a page of what is up for swap from every tile
        IEnumerable<PublicSubject> spare = subjects.Settings.Filter?.Kind == PublicPageFilterKind.Swap
            ? subjects.Plants.Concat(subjects.Cuttings)
            : subjects.IsOn(PublicPartKind.Swap) ? subjects.Swap : [];
        var swapById = spare.ToDictionary(s => s.Id);

        var plants = CompareSubjects(subjects).Select((subject, index) =>
        {
            var cover = CoverOf(subject.CoverPhotoId, subject.Type, subject.Id, bySubject[subject.Id]);
            var swap = swapById.TryGetValue(subject.Id, out var s) ? s : null;
            var (spare, count, stage) = swap switch
            {
                { Type: SubjectType.Propagation } => (FriendSpare.Cuttings, swap.SpareCount, swap.Stage),
                { Mark: SpareMark.CuttingsToSpare } => (FriendSpare.CuttingsToSpare, 0, (PropagationStage?)null),
                { Mark: SpareMark.UpForSwap } => (FriendSpare.UpForSwap, 0, null),
                _ => (FriendSpare.None, 0, null)
            };
            // The page only links to a plant's own address when stories are on, so the id is left out otherwise
            return (Index: index, Plant: new FriendPlant(
                subjects.Settings.ShowStories ? subject.Id : null, subject.Type, subject.Name, subject.NameGenus, subject.NameSpecies, subject.NameCultivar, spare, count, stage,
                cover is null ? null : new SharePhoto(cover.Id, cover.Frame, cover.Width, cover.Height, cover.Description)));
        })
        .OrderBy(p => p.Plant.Spare == FriendSpare.None ? int.MaxValue : (int)p.Plant.Spare)
        .ThenBy(p => p.Index)
        .Select(p => p.Plant)
        .ToList();

        IReadOnlyList<FriendWish> wishes = subjects.IsOn(PublicPartKind.Wishlist)
            ? [.. subjects.Wishlist.Select(l => new FriendWish(l.Text, l.Genus, l.Species, l.Cultivar))]
            : [];

        return new FriendList(null, plants, wishes, subjects.IsOn(PublicPartKind.Wishlist), swapRequests ? swapContact : null, []);
    }

    private static PublicTile TileOf(PublicSubject subject, ILookup<Guid, Photo> bySubject, List<DateTimeOffset>? changes)
    {
        var cover = CoverOf(subject.CoverPhotoId, subject.Type, subject.Id, bySubject[subject.Id]);
        changes?.Add(subject.UpdatedAt);
        if (cover is not null)
            changes?.Add(cover.UpdatedAt);
        return new PublicTile(
            subject.Id,
            subject.Type,
            subject.Name,
            subject.Latin,
            subject.Cultivar,
            cover is null ? null : new SharePhoto(cover.Id, cover.Frame, cover.Width, cover.Height, cover.Description),
            subject.Caption);
    }

    /// <summary>
    /// The cover of a tile: the subject's chosen cover when that photo shows and is its own, else its
    /// newest own photo that shows, else none.
    /// </summary>
    /// <param name="photos">Photos of any subject that have an image on the server.</param>
    public static Photo? CoverOf(Guid? coverId, SubjectType type, Guid subjectId, IEnumerable<Photo> photos)
    {
        var own = photos.Where(p => p.SubjectType == type && p.SubjectId == subjectId && ShowsPhoto(p)).ToList();
        return own.FirstOrDefault(p => p.Id == coverId)
            ?? own.OrderByDescending(p => p.TakenAt).ThenBy(p => p.Id).FirstOrDefault();
    }

    /// <summary>
    /// The story of a plant, or null when stories are off or the plant doesn't show. This is the share
    /// page of the plant without the text of its notes, with what is hidden left out and no way to
    /// keep its history.
    /// </summary>
    /// <param name="parent">The plant it was propagated from.</param>
    /// <param name="from">The propagation it was potted up from.</param>
    /// <param name="taken">The propagations taken from it.</param>
    /// <param name="photos">Photos of the plant and of the propagation it came from, with an image on the server.</param>
    public static SharePageModel? PlantStory(
        PublicPageSettings settings, Plant plant, Plant? parent, Propagation? from, IEnumerable<Propagation> taken,
        IEnumerable<Photo> photos, IEnumerable<TimelineEntry> entries, IEnumerable<ReceivedHistory> received,
        TimeZoneInfo zone, DateOnly today)
    {
        settings = settings.Effective;
        if (!settings.ShowStories || !Shows(settings, plant))
            return null;

        var photoList = photos.ToList();
        var visibleFrom = from is { IsDeleted: false, HiddenFromPublicPage: false } ? from : null;
        var takenList = taken.ToList();
        var visibleTaken = takenList.Where(p => !p.IsDeleted && !p.HiddenFromPublicPage && !ExampleFamily.PropagationIds.Contains(p.Id)).ToList();
        // A hidden cutting leaves no trace: not in the count, and no Propagated milestone for it
        var hiddenTaken = takenList.Where(p => !visibleTaken.Contains(p)).Select(p => p.Id).ToHashSet();
        entries = entries.Where(e => !(e.Kind == TimelineKind.Propagated && e.RelatedId is { } related && hiddenTaken.Contains(related))).ToList();
        var propagations = visibleTaken.ToDictionary(p => p.Id);
        if (visibleFrom is not null)
            propagations[visibleFrom.Id] = visibleFrom;

        var model = SharePage.ForPlant(
            plant,
            parent is not null && Shows(settings, parent) ? parent : null,
            visibleFrom,
            visibleTaken,
            photoList,
            entries,
            received,
            propagations,
            StorySettings(photoList),
            zone,
            today);
        return model with { CanKeep = false };
    }

    /// <summary>The story of a cutting, or null when stories or cuttings are off or it doesn't show. See <see cref="PlantStory"/>.</summary>
    public static SharePageModel? PropagationStory(
        PublicPageSettings settings, Propagation propagation, Plant? parent,
        IEnumerable<Photo> photos, IEnumerable<TimelineEntry> entries, IEnumerable<ReceivedHistory> received,
        TimeZoneInfo zone, DateOnly today)
    {
        settings = settings.Effective;
        if (!settings.ShowStories || !settings.ShowPropagations || !Shows(settings, propagation))
            return null;

        var photoList = photos.ToList();
        var model = SharePage.ForPropagation(
            propagation,
            parent is not null && Shows(settings, parent) ? parent : null,
            photoList,
            entries,
            received,
            StorySettings(photoList),
            zone,
            today);
        return model with { CanKeep = false };
    }

    // Notes show as photos only, and the photos the owner hid are left out wherever they would come up
    private static ShareLinkSettings StorySettings(IEnumerable<Photo> photos) =>
        new(ShowNotes: false, Name: null, Line: null, LeftOutPhotoIds: [.. photos.Where(p => p.HiddenFromPublicPage).Select(p => p.Id)]);

    /// <summary>
    /// Whether the photo endpoint may serve a photo: only when it is the cover of a tile that shows,
    /// or, with stories on, when it is on the story of a plant or cutting that shows.
    /// </summary>
    /// <param name="photo">The photo asked for.</param>
    /// <param name="plant">The plant the photo is of, when it is of a plant.</param>
    /// <param name="propagation">The propagation the photo is of, when it is of a propagation.</param>
    /// <param name="subjectPhotos">All the photos of that plant or propagation that have an image on the server.</param>
    /// <param name="pottedUp">The plants that were potted up from that propagation. Only read for a photo of a propagation.</param>
    public static bool ServesPhoto(
        PublicPageSettings settings, Photo photo, Plant? plant, Propagation? propagation,
        IReadOnlyCollection<Photo> subjectPhotos, IReadOnlyCollection<Plant> pottedUp, TimeZoneInfo zone)
    {
        settings = settings.Effective;
        if (!ShowsPhoto(photo))
            return false;

        if (photo.SubjectType == SubjectType.Plant)
        {
            if (plant is null || plant.Id != photo.SubjectId || !Shows(settings, plant))
                return false;
            // A plant's tile is always on the page, and its story is when stories are on
            return settings.ShowStories || CoverOf(plant.CoverPhotoId, SubjectType.Plant, plant.Id, subjectPhotos)?.Id == photo.Id;
        }

        if (photo.SubjectType != SubjectType.Propagation || propagation is null || propagation.Id != photo.SubjectId)
            return false;

        if (Shows(settings, propagation))
        {
            // Its tile is on the page under Cuttings, or under Up for swap while it has some to spare
            var tile = settings.ShowPropagations || (settings.ShowSwap && propagation.SpareAvailable > 0);
            if (tile && CoverOf(propagation.CoverPhotoId, SubjectType.Propagation, propagation.Id, subjectPhotos)?.Id == photo.Id)
                return true;
            if (settings.ShowStories && settings.ShowPropagations)
                return true;
        }

        // The rooting a shown plant was potted up from is the start of that plant's story
        if (settings.ShowStories && propagation is { IsDeleted: false, HiddenFromPublicPage: false })
        {
            foreach (var potted in pottedUp)
            {
                if (potted.FromPropagationId == propagation.Id && Shows(settings, potted)
                    && SharePage.RootingPhotos(potted, propagation, [photo], zone).Count > 0)
                    return true;
            }
        }

        return false;
    }
}
