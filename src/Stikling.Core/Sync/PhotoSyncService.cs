using Stikling.Core.People;

namespace Stikling.Core.Sync;

/// <summary>
/// The photos on this device that sync has to move, kept as two lists by photo id: the ones whose
/// images may not have reached the server yet, and the ones that have no thumbnail here yet. Both
/// come back in the same order every time, so a sync can carry on after the last id it got.
/// </summary>
public interface IPhotoSyncStore
{
    Task<IReadOnlyList<Guid>> GetUploadsAsync(Guid? after, int max);

    Task RemoveUploadsAsync(IReadOnlyCollection<Guid> ids);

    Task<IReadOnlyList<Guid>> GetDownloadsAsync(Guid? after, int max);

    Task RemoveDownloadsAsync(IReadOnlyCollection<Guid> ids);

    /// <summary>Who added each of these photos, by what its record on this device says. A photo with no record here, or no one noted, is null.</summary>
    Task<IReadOnlyDictionary<Guid, Guid?>> GetCreatedByAsync(IReadOnlyCollection<Guid> photoIds);

    /// <summary>True when the photo's record on this device is deleted.</summary>
    Task<bool> IsPhotoDeletedAsync(Guid id);

    /// <summary>
    /// Whether the photo's record is still on the list of changes to send, for example since the server
    /// refused it. What the server says about the photo is then about an older version of it.
    /// </summary>
    Task<bool> IsPhotoPendingAsync(Guid id);

    Task<bool> HasImageAsync(Guid id, PhotoSize size);
}

/// <summary>What happened to one image sent to the server.</summary>
public enum UploadOutcome
{
    Uploaded,

    /// <summary>The image isn't on this device, e.g. the photo was deleted here.</summary>
    NotHere,

    /// <summary>The server doesn't have the photo's record yet, so it can't take the image. It's tried again next time.</summary>
    NotYet,

    /// <summary>The photo was deleted, so the server doesn't want its image.</summary>
    Gone,

    /// <summary>The collection's photos have used all the space it has on the server.</summary>
    Full,

    /// <summary>The server will never take this image, e.g. it isn't a WebP or a JPEG. Sending it again wouldn't help.</summary>
    Refused,

    /// <summary>The person's role no longer lets them send this image. It stays on the list.</summary>
    Forbidden,
}

/// <summary>
/// The photo images on the server, as the signed-in person. The image data goes straight between
/// the server and the device's storage, so the app itself never holds it.
/// </summary>
public interface IPhotoServer
{
    Task<IReadOnlyList<StoredPhoto>> GetStoredAsync(Guid collectionId, IReadOnlyList<Guid> ids);

    /// <summary>Sends the image kept on this device.</summary>
    Task<UploadOutcome> UploadAsync(Guid collectionId, Guid photoId, PhotoSize size, CancellationToken cancellationToken = default);

    /// <summary>Fetches the image and keeps it on this device. False when the server doesn't have it.</summary>
    Task<bool> DownloadAsync(Guid collectionId, Guid photoId, PhotoSize size, CancellationToken cancellationToken = default);
}

/// <param name="Uploaded">Photos whose images reached the server.</param>
/// <param name="Downloaded">Thumbnails fetched, so the screen can show them.</param>
/// <param name="CollectionFull">True when uploads stopped because the collection has no space left.</param>
/// <param name="Refused">Photos with an image the server won't take. They stay on this device and on the upload list.</param>
public sealed record PhotoSyncResult(int Uploaded, int Downloaded, bool CollectionFull, int Refused = 0);

/// <summary>
/// Moves photo images between this device and the server, after <see cref="SyncService"/> has
/// synced the records. Every device keeps all the thumbnails, so lists look complete offline. A
/// full-size image only goes up from the device it was added on, and is fetched by other devices
/// when it's opened.
/// </summary>
public sealed class PhotoSyncService(IPhotoSyncStore store, IPhotoServer server, RefusedUploads? refusals = null)
{
    private readonly RefusedUploads refusals = refusals ?? new RefusedUploads();

    /// <summary>How many thumbnails are fetched at the same time.</summary>
    internal const int DownloadsAtOnce = 6;

    /// <param name="me">
    /// The person's place in the collection. An editor sends every photo's images, a helper only those of the
    /// photos they added, and a viewer none. They all fetch.
    /// </param>
    public async Task<PhotoSyncResult> SyncAsync(Guid collectionId, MemberAccess me, CancellationToken cancellationToken = default)
    {
        var (uploaded, full, refused) = await UploadAsync(collectionId, me, cancellationToken);
        var downloaded = await DownloadAsync(collectionId, cancellationToken);
        return new PhotoSyncResult(uploaded, downloaded, full, refused);
    }

    private async Task<(int Uploaded, bool Full, int Refused)> UploadAsync(Guid collectionId, MemberAccess me, CancellationToken cancellationToken)
    {
        var uploaded = 0;
        var refused = 0;
        Guid? after = null;
        while (true)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var batch = await store.GetUploadsAsync(after, PhotoRules.BatchSize);
            if (batch.Count == 0)
                break;
            after = batch[^1];

            // A helper can check all photos but can only send their own.
            var done = new List<Guid>();
            IReadOnlyDictionary<Guid, Guid?>? authors = null;
            if (me.CanLog && !me.CanEdit)
                authors = await store.GetCreatedByAsync(batch);

            // A photo whose images are already there only comes off the list
            var stored = (await server.GetStoredAsync(collectionId, batch)).ToDictionary(p => p.Id);
            foreach (var id in batch)
            {
                stored.TryGetValue(id, out var there);
                if (there is { Thumbnail: true, Full: true })
                {
                    done.Add(id);
                    continue;
                }

                // One deleted here isn't sent, also when its delete hasn't reached the server yet. Putting it
                // back lists it again
                if (await store.IsPhotoDeletedAsync(id))
                {
                    refusals.Forget(id);
                    done.Add(id);
                    continue;
                }

                // Everyone can check which sizes reached the server. A device may only have a thumbnail.
                if (!me.CanLog || authors is not null && authors.GetValueOrDefault(id) != me.PersonId)
                {
                    if ((there?.Thumbnail == true || !await store.HasImageAsync(id, PhotoSize.Thumbnail))
                        && (there?.Full == true || !await store.HasImageAsync(id, PhotoSize.Full)))
                        done.Add(id);
                    continue;
                }

                if (refusals.WaitsForRecord(collectionId, id))
                    continue;

                var keep = false;
                var sent = false;
                var turnedAway = false;

                // The thumbnail first, since that's what the other devices fetch straight away
                foreach (var (size, isThere) in new[] { (PhotoSize.Thumbnail, there?.Thumbnail == true), (PhotoSize.Full, there?.Full == true) })
                {
                    if (isThere)
                        continue;

                    var outcome = refusals.Has(collectionId, id, size)
                        ? UploadOutcome.Refused
                        : await server.UploadAsync(collectionId, id, size, cancellationToken);
                    if (outcome == UploadOutcome.Full)
                    {
                        await store.RemoveUploadsAsync(done);
                        return (uploaded, true, refused);
                    }

                    if (outcome == UploadOutcome.Gone || outcome == UploadOutcome.Forbidden)
                    {
                        // A role can change during upload. A deletion can also be older than a
                        // restored record here whose details the server has refused.
                        keep = outcome == UploadOutcome.Forbidden || await store.IsPhotoPendingAsync(id);
                        turnedAway = false;
                        break;
                    }
                    if (outcome == UploadOutcome.NotYet)
                    {
                        keep = true;

                        // The server takes the record before the images, so while it doesn't have the
                        // thumbnail yet there's no point trying the full size too
                        if (size == PhotoSize.Thumbnail)
                            break;
                    }
                    else if (outcome == UploadOutcome.Uploaded)
                        sent = true;
                    else if (outcome == UploadOutcome.Refused)
                    {
                        refusals.Add(collectionId, id, size);
                        turnedAway = true;
                    }
                }

                // One the server won't take stays on the list, so it is counted for as long as this device has
                // the only copy
                if (keep)
                    refusals.TurnedAwayForRecord(collectionId, id);
                if (turnedAway)
                    refused++;
                else if (!keep)
                    done.Add(id);
                if (sent)
                    uploaded++;
            }

            await store.RemoveUploadsAsync(done);
            if (batch.Count < PhotoRules.BatchSize)
                break;
        }

        return (uploaded, false, refused);
    }

    private async Task<int> DownloadAsync(Guid collectionId, CancellationToken cancellationToken)
    {
        var downloaded = 0;
        Guid? after = null;
        while (true)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var batch = await store.GetDownloadsAsync(after, PhotoRules.BatchSize);
            if (batch.Count == 0)
                break;
            after = batch[^1];

            // One not on the server yet stays on the list until the device it was taken on sends it.
            // A few are fetched at a time, since a device where someone just signed in has them all to get.
            var done = new List<Guid>();
            var there = (await server.GetStoredAsync(collectionId, batch)).Where(p => p.Thumbnail);
            foreach (var group in there.Chunk(DownloadsAtOnce))
            {
                var fetched = await Task.WhenAll(group.Select(async photo =>
                    (photo.Id, Ok: await server.DownloadAsync(collectionId, photo.Id, PhotoSize.Thumbnail, cancellationToken))));
                foreach (var (id, ok) in fetched)
                {
                    if (ok)
                    {
                        done.Add(id);
                        downloaded++;
                    }
                }
            }

            await store.RemoveDownloadsAsync(done);
            if (batch.Count < PhotoRules.BatchSize)
                break;
        }

        return downloaded;
    }
}
