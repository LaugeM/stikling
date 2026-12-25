namespace Stikling.Core.Sync;

/// <summary>
/// The images and files the server has said it will never take. They stay on the upload list, since this
/// device may have the only copy, but the same bytes aren't sent over and over. Pass the same one to every
/// sync. It is only kept in memory, so each is tried once more when the app is opened again, when a newer
/// server may take it.
/// <para>
/// It also holds back the bytes of a photo or file while the server refuses its record. They are tried once
/// first, since the server can have the record and only refuse the last change to it. When it turns them away
/// for the record's sake, they wait until it takes the record, and then go up in the same sync.
/// </para>
/// </summary>
public sealed class RefusedUploads
{
    // The records the server refused when they were last sent, and those of them whose bytes it then turned away
    private readonly HashSet<(Guid CollectionId, Guid Id)> refusedRecords = [];
    private readonly HashSet<(Guid CollectionId, Guid Id)> waiting = [];

    // A photo's two sizes are kept apart, so one that is refused doesn't hold back the other. A file has no size
    private readonly HashSet<(Guid CollectionId, Guid Id, PhotoSize? Size)> refused = [];

    internal void Add(Guid collectionId, Guid id, PhotoSize? size = null) => refused.Add((collectionId, id, size));

    internal bool Has(Guid collectionId, Guid id, PhotoSize? size = null) => refused.Contains((collectionId, id, size));

    /// <summary>Notes which records the server refused, of any kind. What waited for any other record is sent again.</summary>
    public void RecordsSent(Guid collectionId, IReadOnlyCollection<Guid> refusedIds)
    {
        refusedRecords.RemoveWhere(r => r.CollectionId == collectionId);
        refusedRecords.UnionWith(refusedIds.Select(id => (collectionId, id)));
        waiting.RemoveWhere(w => w.CollectionId == collectionId && !refusedRecords.Contains(w));
    }

    /// <summary>The server turned the bytes away because of what it knows of their record.</summary>
    internal void TurnedAwayForRecord(Guid collectionId, Guid id)
    {
        if (refusedRecords.Contains((collectionId, id)))
            waiting.Add((collectionId, id));
    }

    internal bool WaitsForRecord(Guid collectionId, Guid id) => waiting.Contains((collectionId, id));

    /// <summary>Forgets a photo or file that was deleted, so it is tried again if it is put back.</summary>
    internal void Forget(Guid id)
    {
        refused.RemoveWhere(r => r.Id == id);
        waiting.RemoveWhere(w => w.Id == id);
    }

    /// <summary>Forgets them all, for when someone signs out or a backup may have brought back other bytes.</summary>
    public void Clear()
    {
        refused.Clear();
        refusedRecords.Clear();
        waiting.Clear();
    }
}
