using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Timeline;

namespace Stikling.Core.Sharing;

/// <summary>
/// The public collection page endpoints of the API, as the signed-in person. A call the server turned
/// away comes back as a failure with its status, so the app can use its own words for it.
/// </summary>
public interface IPublicPageServer
{
    /// <summary>The collection's page. A collection with no page on is a success with no value.</summary>
    Task<ShareOutcome<PublicPageInfo?>> GetAsync(Guid collectionId);

    Task<ShareOutcome<PublicPageInfo>> TurnOnAsync(Guid collectionId, TurnOnPublicPageRequest request);

    Task<ShareOutcome<PublicPageInfo>> UpdateAsync(Guid collectionId, UpdatePublicPageRequest request);

    Task<ShareOutcome<PublicPageInfo>> SetNameAsync(Guid collectionId, SetPublicPageNameRequest request);

    Task<ShareOutcome<bool>> TurnOffAsync(Guid collectionId);

    /// <summary>The pages for part of the collection that are on, oldest first.</summary>
    Task<ShareOutcome<IReadOnlyList<PublicPageInfo>>> GetFilteredAsync(Guid collectionId);

    Task<ShareOutcome<PublicPageInfo>> TurnOnFilteredAsync(Guid collectionId, TurnOnFilteredPageRequest request);

    Task<ShareOutcome<PublicPageInfo>> UpdateFilteredAsync(Guid collectionId, Guid pageId, UpdatePublicPageRequest request);

    Task<ShareOutcome<bool>> TurnOffFilteredAsync(Guid collectionId, Guid pageId);

    /// <summary>Points the pages for a tag at its new name. Answers how many pages changed.</summary>
    Task<ShareOutcome<int>> RenameTagAsync(Guid collectionId, RenamePageTagRequest request);
}

/// <summary>
/// Tags renamed on this device that the pages for them haven't followed yet. They are kept on the device
/// for the database that is open, so a rename made offline reaches the server at the next sync.
/// </summary>
public interface IPendingTagRenames
{
    Task<IReadOnlyList<RenamePageTagRequest>> LoadAsync();

    Task SaveAsync(IReadOnlyList<RenamePageTagRequest> renames);
}

/// <summary>
/// The collection's public page and its pages for part of the collection, kept in memory. Nothing is saved
/// on the device: the pages live on the server, so they are fetched after each sync and are unknown when
/// nobody is signed in or the server can't be reached. Hiding a plant, cutting or photo is saved on the
/// record itself and syncs like any other change. A renamed tag is the one thing kept on the device, until
/// the pages for it have followed.
/// </summary>
public sealed class PublicPageService(
    IPublicPageServer server, PlantService plants, PropagationService propagations, TimelineService timeline,
    IPendingTagRenames? pendingRenames = null, TimeProvider? clock = null)
{
    private readonly TimeProvider clock = clock ?? TimeProvider.System;
    private readonly SemaphoreSlim saving = new(1, 1);
    private Guid? collectionId;

    /// <summary>The page that is on, or null when it is off or not known yet. See <see cref="Known"/>.</summary>
    public PublicPageInfo? Page { get; private set; }

    /// <summary>True once the server has said whether a page is on, so a null <see cref="Page"/> means Off.</summary>
    public bool Known { get; private set; }

    /// <summary>The pages for part of the collection that are on, oldest first. Empty until known.</summary>
    public IReadOnlyList<PublicPageInfo> FilteredPages { get; private set; } = [];

    /// <summary>Whether any public page is on, for the whole collection or a part of it.</summary>
    public bool AnyOn => Page is not null || FilteredPages.Count > 0;

    /// <summary>The page for part of the collection with this id, or null.</summary>
    public PublicPageInfo? Filtered(Guid id) => FilteredPages.FirstOrDefault(p => p.Id == id);

    /// <summary>Raised when the page, or whether it is known, changed, so a screen showing it can draw it again.</summary>
    public event Action? Changed;

    /// <summary>Fetches the collection's page. When that fails the last known state is kept. A different collection starts unknown. Never throws.</summary>
    public async Task RefreshAsync(Guid forCollection)
    {
        if (collectionId != forCollection)
            Forget();
        collectionId = forCollection;

        try
        {
            await SendRenamesAsync(forCollection);
            var found = await server.GetAsync(forCollection);
            if (!found.Ok)
                return;
            var filtered = await server.GetFilteredAsync(forCollection);
            Keep(found.Value, filtered.Ok ? filtered.Value ?? [] : null);
        }
        catch (Exception)
        {
            // A refresh must never stop a sync, and a brief outage keeps what was known
        }
    }

    /// <summary>
    /// Asks the server now, for the settings screen. A failure keeps what was known and says why.
    /// A device that hasn't synced yet doesn't know the collection and answers as if offline.
    /// </summary>
    public async Task<ShareOutcome<PublicPageInfo?>> LoadAsync()
    {
        if (collectionId is not { } collection)
            return ShareOutcome<PublicPageInfo?>.Failure("No collection yet.", offline: true);

        ShareOutcome<PublicPageInfo?> found;
        ShareOutcome<IReadOnlyList<PublicPageInfo>> filtered;
        try
        {
            found = await server.GetAsync(collection);
            if (!found.Ok)
                return found;
            filtered = await server.GetFilteredAsync(collection);
        }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException)
        {
            return ShareOutcome<PublicPageInfo?>.Failure(e.Message, offline: true);
        }

        // A server from before pages for part of the collection answers 404 to those, which reads as none
        Keep(found.Value, filtered.Ok ? filtered.Value ?? [] : null);
        return found;
    }

    /// <summary>Forgets the page, e.g. when nobody is signed in.</summary>
    public void Clear()
    {
        collectionId = null;
        Forget();
    }

    // The collection stays known, so the page can still be asked for once the server answers
    private void Forget()
    {
        if (Page is null && !Known && FilteredPages.Count == 0)
            return;

        Page = null;
        FilteredPages = [];
        Known = false;
        Changed?.Invoke();
    }

    // The page of the whole collection, and the pages for part of it when they were fetched too
    private void Keep(PublicPageInfo? page, IReadOnlyList<PublicPageInfo>? filtered = null)
    {
        var filteredNow = filtered ?? FilteredPages;
        if (Known && Page == page && filteredNow.SequenceEqual(FilteredPages))
            return;

        Page = page;
        FilteredPages = filteredNow;
        Known = true;
        Changed?.Invoke();
    }

    // One page for part of the collection changed, or went with null
    private void KeepFiltered(Guid id, PublicPageInfo? page)
    {
        var list = FilteredPages.Where(p => p.Id != id).ToList();
        if (page is not null)
        {
            var at = FilteredPages.ToList().FindIndex(p => p.Id == id);
            list.Insert(at < 0 ? list.Count : at, page);
        }
        Keep(Page, list);
    }

    /// <summary>Turns the page on, written in the app's language. If one is on already, that one comes back.</summary>
    /// <param name="timeZone">The device's IANA time zone id.</param>
    public async Task<ShareOutcome<PublicPageInfo>> TurnOnAsync(string? timeZone, string? language)
    {
        if (collectionId is not { } collection)
            return NotSynced<PublicPageInfo>();

        var result = await server.TurnOnAsync(collection, new TurnOnPublicPageRequest(timeZone, PublicPageLanguages.Normalize(language)));
        if (result.Ok && result.Value is { } page)
            Keep(page);
        return result;
    }

    /// <summary>
    /// Saves the settings of the page whole, with the title and the line cleaned. Saves made one after the
    /// other reach the server in that order.
    /// </summary>
    public async Task<ShareOutcome<PublicPageInfo>> UpdateAsync(PublicPageInfo settings, string? timeZone, string? language)
    {
        if (collectionId is not { } collection)
            return NotSynced<PublicPageInfo>();

        await saving.WaitAsync();
        try
        {
            var result = await server.UpdateAsync(collection, new UpdatePublicPageRequest(
                ShareLinkRules.Clean(settings.Title),
                ShareLinkRules.Clean(settings.Line),
                settings.Layout,
                settings.Order,
                settings.ShowPropagations,
                settings.ShowSwap,
                settings.ShowWishlist,
                settings.ShowStories,
                settings.Searchable,
                PublicPageLanguages.Normalize(language),
                timeZone,
                settings.SwapRequests,
                PublicPageRules.CleanContact(settings.SwapContact)));
            if (result.Ok && result.Value is { } saved)
                Keep(saved);
            return result;
        }
        finally
        {
            saving.Release();
        }
    }

    /// <summary>
    /// Gives the page a name, or gives its name up with null or nothing. A name that breaks the rules is
    /// turned away here with the problem, without asking the server.
    /// </summary>
    public async Task<ShareOutcome<PublicPageInfo>> SetNameAsync(string? name)
    {
        if (collectionId is not { } collection)
            return NotSynced<PublicPageInfo>();

        var normalized = PublicPageRules.NormalizeName(name);
        if (normalized is not null && PublicPageRules.CheckName(normalized) is { } problem)
            return ShareOutcome<PublicPageInfo>.Failure("The name can't be used.", status: 400, nameProblem: problem);

        await saving.WaitAsync();
        try
        {
            var result = await server.SetNameAsync(collection, new SetPublicPageNameRequest(normalized));
            if (result.Ok && result.Value is { } saved)
                Keep(saved);
            return result;
        }
        finally
        {
            saving.Release();
        }
    }

    /// <summary>Turns the page off for good. Turning it on again makes a new address.</summary>
    public async Task<ShareOutcome<bool>> TurnOffAsync()
    {
        if (collectionId is not { } collection)
            return NotSynced<bool>();

        var result = await server.TurnOffAsync(collection);
        if (result.Ok)
            Keep(null);
        return result;
    }

    /// <summary>
    /// Turns on a page for part of the collection, written in the app's language. A genus or tag is tidied
    /// first, and one that can't be used is turned away here with status 400. If a page for the same part is
    /// on already, that one comes back.
    /// </summary>
    public async Task<ShareOutcome<PublicPageInfo>> TurnOnFilteredAsync(PublicPageFilterKind kind, string? value, string? timeZone, string? language)
    {
        if (collectionId is not { } collection)
            return NotSynced<PublicPageInfo>();

        if (PublicPageFilter.Clean(kind, value) is not { } filter)
            return ShareOutcome<PublicPageInfo>.Failure("Pick a genus or a tag.", status: 400);

        var result = await server.TurnOnFilteredAsync(collection,
            new TurnOnFilteredPageRequest(filter.Kind, filter.Value, timeZone, PublicPageLanguages.Normalize(language)));
        if (result.Ok && result.Value is { } page)
            KeepFiltered(page.Id, page);
        return result;
    }

    /// <summary>Saves the settings of a page for part of the collection whole, with the title and the line cleaned.</summary>
    public async Task<ShareOutcome<PublicPageInfo>> UpdateFilteredAsync(PublicPageInfo settings, string? timeZone, string? language)
    {
        if (collectionId is not { } collection)
            return NotSynced<PublicPageInfo>();

        await saving.WaitAsync();
        try
        {
            var result = await server.UpdateFilteredAsync(collection, settings.Id, new UpdatePublicPageRequest(
                ShareLinkRules.Clean(settings.Title),
                ShareLinkRules.Clean(settings.Line),
                settings.Layout,
                settings.Order,
                settings.ShowPropagations,
                ShowSwap: false,
                ShowWishlist: false,
                settings.ShowStories,
                settings.Searchable,
                PublicPageLanguages.Normalize(language),
                timeZone));
            if (result.Ok && result.Value is { } saved)
                KeepFiltered(saved.Id, saved);
            else if (result.Status == 404)
                KeepFiltered(settings.Id, null);
            return result;
        }
        finally
        {
            saving.Release();
        }
    }

    /// <summary>Turns a page for part of the collection off for good. The other pages stay as they are.</summary>
    public async Task<ShareOutcome<bool>> TurnOffFilteredAsync(Guid pageId)
    {
        if (collectionId is not { } collection)
            return NotSynced<bool>();

        var result = await server.TurnOffFilteredAsync(collection, pageId);
        if (result.Ok)
            KeepFiltered(pageId, null);
        return result;
    }

    /// <summary>
    /// A tag was renamed on the plants, so the pages for it should follow. The rename is kept on the device and
    /// sent at the next sync, or now when the collection is known, so it isn't lost while offline.
    /// </summary>
    public async Task TagRenamedAsync(string from, string to)
    {
        if (pendingRenames is null || PlantTags.Clean(from) is not { } old || PlantTags.Clean(to) is not { } name || old == name)
            return;

        var renames = (await pendingRenames.LoadAsync()).ToList();
        renames.Add(new RenamePageTagRequest(old, name, clock.GetUtcNow()));
        await pendingRenames.SaveAsync(renames);

        if (collectionId is { } collection)
        {
            try
            {
                await SendRenamesAsync(collection);
                var filtered = await server.GetFilteredAsync(collection);
                if (filtered.Ok)
                    Keep(Page, filtered.Value ?? []);
            }
            catch (Exception)
            {
                // Kept for the next sync
            }
        }
    }

    // Sends the renames in the order they were made. One the server can't take now stops the rest, so a
    // rename of a rename never arrives first. One it turned away for good is dropped.
    private async Task SendRenamesAsync(Guid collection)
    {
        if (pendingRenames is null)
            return;

        var renames = (await pendingRenames.LoadAsync()).ToList();
        if (renames.Count == 0)
            return;

        var sent = 0;
        foreach (var rename in renames)
        {
            var result = await server.RenameTagAsync(collection, rename);
            if (!result.Ok && (result.Offline || result.Status is 401 or 429 or >= 500))
                break;
            sent++;
        }

        if (sent > 0)
            await pendingRenames.SaveAsync(renames.Skip(sent).ToList());
    }

    private static ShareOutcome<T> NotSynced<T>() => ShareOutcome<T>.Failure("No collection yet.", offline: true);

    /// <summary>Keeps a plant off the page, or lets it show again. It reaches the page after the next sync.</summary>
    public Task SetPlantHiddenAsync(Plant plant, bool hidden) => plants.SetHiddenFromPublicPageAsync(plant, hidden);

    /// <summary>Keeps a cutting off the page, or lets it show again.</summary>
    public Task SetPropagationHiddenAsync(Propagation propagation, bool hidden) => propagations.SetHiddenFromPublicPageAsync(propagation, hidden);

    /// <summary>Keeps a photo off the page, or lets it show again.</summary>
    public Task SetPhotoHiddenAsync(Photo photo, bool hidden) => timeline.SetPhotoHiddenFromPublicPageAsync(photo, hidden);
}
