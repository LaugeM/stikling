namespace Stikling.Core.Sync;

/// <summary>
/// The photos and files the server has said it will never take. They stay on the upload list, since this
/// device may have the only copy, but the same bytes aren't sent over and over. Pass the same one to every
/// sync. It is only kept in memory, so each is tried once more when the app is opened again, when a newer
/// server may take it.
/// </summary>
public sealed class RefusedUploads
{
    private readonly HashSet<(Guid CollectionId, Guid Id)> refused = [];

    internal void Add(Guid collectionId, Guid id) => refused.Add((collectionId, id));

    internal bool Has(Guid collectionId, Guid id) => refused.Contains((collectionId, id));

    /// <summary>Forgets them all, for when someone signs out.</summary>
    public void Clear() => refused.Clear();
}
