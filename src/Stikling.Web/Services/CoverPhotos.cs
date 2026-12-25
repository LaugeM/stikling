using Stikling.Core.Models;
using Stikling.Core.Timeline;

namespace Stikling.Web.Services;

/// <summary>
/// Which photos are reference photos or deleted, so a cover that became one (on another device, or by a
/// helper, who can't change the plant) stops showing as the cover everywhere it's drawn. Worked out when it's shown: the stored cover is never
/// changed, and a cover whose photo isn't here yet shows as before.
/// </summary>
public sealed class CoverPhotos(IPhotoRepository photos)
{
    private IReadOnlySet<Guid> references = new HashSet<Guid>();
    private IReadOnlySet<Guid> notCovers = new HashSet<Guid>();
    private Task? loading;

    /// <summary>Raised after the reference photos or the deleted ones changed, so what shows covers can be drawn again.</summary>
    public event Action? Changed;

    /// <summary>The reference photos of plants and propagations. Empty until <see cref="EnsureLoadedAsync"/> is done.</summary>
    public IReadOnlySet<Guid> ReferenceIds => references;

    /// <summary>The reference photos and the deleted ones, which are never shown as a cover.</summary>
    public IReadOnlySet<Guid> NotCoverIds => notCovers;

    /// <summary>The cover to show: the chosen one, or null when it's a reference photo or deleted.</summary>
    public Guid? Shown(Guid? cover)
    {
        // The first drawing starts reading; Changed draws again when it's done
        _ = EnsureLoadedAsync();
        return PhotoKinds.Shown(cover, notCovers);
    }

    /// <summary>Reads the photos once, for whoever needs them before drawing.</summary>
    public Task EnsureLoadedAsync() => loading ??= RefreshAsync();

    /// <summary>Reads them again, e.g. when sync brought changes or a deleted photo was put back.</summary>
    public async Task RefreshAsync()
    {
        var found = (await photos.GetAllAsync())
            .Where(p => p.IsReference && p.SubjectType is SubjectType.Plant or SubjectType.Propagation)
            .Select(p => p.Id)
            .ToHashSet();
        var hidden = (await photos.GetDeletedIdsAsync()).Union(found).ToHashSet();
        // A successful refresh after sync replaces a failed first read.
        if (loading is { IsFaulted: true })
            loading = Task.CompletedTask;
        var changed = !found.SetEquals(references) || !hidden.SetEquals(notCovers);
        references = found;
        notCovers = hidden;
        if (changed)
            Changed?.Invoke();
    }
}
