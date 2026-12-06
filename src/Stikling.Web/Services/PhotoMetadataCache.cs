using Stikling.Core.Models;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;

namespace Stikling.Web.Services;

/// <summary>
/// Photo details (size, frame) held in memory, so the many thumbnail PhotoImage instances on a page
/// don't each ask IndexedDB when they mount, and don't storm it again on every sync received.
/// Loaded once on demand, then dropped when a photo is written or a sync or backup restore comes in.
/// </summary>
public sealed class PhotoMetadataCache : IDisposable
{
    private readonly IPhotoRepository photos;
    private readonly SyncRunner sync;
    private readonly BackupService backup;
    private readonly IndexedDb db;
    private Task<Dictionary<Guid, Photo>>? loaded;

    public PhotoMetadataCache(IPhotoRepository photos, SyncRunner sync, BackupService backup, IndexedDb db)
    {
        this.photos = photos;
        this.sync = sync;
        this.backup = backup;
        this.db = db;
        sync.Received += OnReceived;
        backup.Restored += OnReceived;
        db.StoreChanged += OnStoreChanged;
    }

    /// <summary>A photo's details, like its size and frame, or null when it's deleted or missing.</summary>
    public async Task<Photo?> GetAsync(Guid id)
    {
        var all = await AllAsync();
        if (all.TryGetValue(id, out var photo))
            return photo;

        // Not there when the cache was loaded: one direct look, e.g. for a photo saved moments ago
        photo = await photos.GetAsync(id);
        if (photo is not null)
            all[id] = photo;
        return photo;
    }

    private Task<Dictionary<Guid, Photo>> AllAsync()
    {
        if (loaded is { IsFaulted: true } or { IsCanceled: true })
            loaded = null;
        return loaded ??= LoadAsync();
    }

    private async Task<Dictionary<Guid, Photo>> LoadAsync()
    {
        try
        {
            return (await photos.GetAllAsync()).ToDictionary(p => p.Id);
        }
        catch
        {
            loaded = null;
            throw;
        }
    }

    /// <summary>Drops the cached details, so the next look reads the store again.</summary>
    public void Invalidate() => loaded = null;

    private void OnReceived() => Invalidate();

    private void OnStoreChanged(string store)
    {
        if (store == RecordKinds.Photos.Name)
            Invalidate();
    }

    public void Dispose()
    {
        sync.Received -= OnReceived;
        backup.Restored -= OnReceived;
        db.StoreChanged -= OnStoreChanged;
    }
}
