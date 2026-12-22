namespace Stikling.Core.Sync;

/// <summary>
/// The images and files the server has said it will never take. They stay on the upload list, since this
/// device may have the only copy, but the same bytes aren't sent over and over. Pass the same one to every
/// sync. It is only kept in memory, so each is tried once more when the app is opened again, when a newer
/// server may take it.
/// </summary>
public sealed class RefusedUploads
{
    // A photo's two sizes are kept apart, so one that is refused doesn't hold back the other. A file has no size
    private readonly HashSet<(Guid CollectionId, Guid Id, PhotoSize? Size)> refused = [];

    internal void Add(Guid collectionId, Guid id, PhotoSize? size = null) => refused.Add((collectionId, id, size));

    internal bool Has(Guid collectionId, Guid id, PhotoSize? size = null) => refused.Contains((collectionId, id, size));

    /// <summary>Forgets a photo or file that was deleted, so it is tried again if it is put back.</summary>
    internal void Forget(Guid id) => refused.RemoveWhere(r => r.Id == id);

    /// <summary>Forgets them all, for when someone signs out or a backup may have brought back other bytes.</summary>
    public void Clear() => refused.Clear();
}
