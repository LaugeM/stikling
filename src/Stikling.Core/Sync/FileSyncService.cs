using Stikling.Core.People;

namespace Stikling.Core.Sync;

/// <summary>
/// The attached files on this device whose bytes may not have reached the server yet, listed by
/// file id. They come back in the same order every time, so a sync can carry on after the last id it got.
/// There is no list to download: a file from another device is fetched when someone opens it.
/// </summary>
public interface IFileSyncStore
{
    Task<IReadOnlyList<Guid>> GetFileUploadsAsync(Guid? after, int max);

    Task RemoveFileUploadsAsync(IReadOnlyCollection<Guid> ids);

    /// <summary>True when the file's record on this device is deleted.</summary>
    Task<bool> IsFileDeletedAsync(Guid id);

    /// <summary>
    /// Whether the file's record is still on the list of changes to send, for example since the server
    /// refused it. What the server says about the file is then about an older version of it.
    /// </summary>
    Task<bool> IsFilePendingAsync(Guid id);
}

/// <summary>
/// The attached files' bytes on the server, as the signed-in person. The bytes go straight between
/// the server and the device's storage, so the app itself never holds them.
/// </summary>
public interface IFileServer
{
    /// <summary>Which of these files have their bytes on the server.</summary>
    Task<IReadOnlyList<Guid>> GetStoredFilesAsync(Guid collectionId, IReadOnlyList<Guid> ids);

    /// <summary>Sends the bytes kept on this device. <see cref="UploadOutcome.Refused"/> or <see cref="UploadOutcome.Forbidden"/> when the server turns them away.</summary>
    Task<UploadOutcome> UploadFileAsync(Guid collectionId, Guid fileId, CancellationToken cancellationToken = default);

    /// <summary>Fetches the bytes and keeps them on this device. False when the server doesn't have them.</summary>
    Task<bool> DownloadFileAsync(Guid collectionId, Guid fileId, CancellationToken cancellationToken = default);
}

/// <param name="Uploaded">Files whose bytes reached the server.</param>
/// <param name="CollectionFull">True when uploads stopped because the collection has no space left.</param>
/// <param name="Refused">Files the server won't take. They stay on this device and on the upload list.</param>
public sealed record FileSyncResult(int Uploaded, bool CollectionFull, int Refused = 0);

/// <summary>
/// Sends attached files' bytes to the server, after <see cref="SyncService"/> has synced the records,
/// since the server only takes the bytes of a file whose record it has. Only the device a file was
/// added on sends it. Other devices fetch it when it is opened.
/// </summary>
public sealed class FileSyncService(IFileSyncStore store, IFileServer server, RefusedUploads? refusals = null)
{
    private readonly RefusedUploads refusals = refusals ?? new RefusedUploads();

    /// <param name="me">The person's place in the collection. Only an editor adds files, so only an editor sends them.</param>
    public async Task<FileSyncResult> SyncAsync(Guid collectionId, MemberAccess me, CancellationToken cancellationToken = default)
    {
        if (!me.CanEdit)
            return new FileSyncResult(0, false);

        var uploaded = 0;
        var refused = 0;
        Guid? after = null;
        while (true)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var batch = await store.GetFileUploadsAsync(after, FileRules.BatchSize);
            if (batch.Count == 0)
                break;
            after = batch[^1];

            // A file already there only comes off the list
            var stored = (await server.GetStoredFilesAsync(collectionId, batch)).ToHashSet();
            var done = new List<Guid>(stored);
            foreach (var id in batch.Where(id => !stored.Contains(id)))
            {
                // One deleted here isn't sent, also when its delete hasn't reached the server yet
                if (await store.IsFileDeletedAsync(id))
                {
                    refusals.Forget(id);
                    done.Add(id);
                    continue;
                }

                if (refusals.WaitsForRecord(collectionId, id))
                    continue;

                var outcome = refusals.Has(collectionId, id)
                    ? UploadOutcome.Refused
                    : await server.UploadFileAsync(collectionId, id, cancellationToken);
                if (outcome == UploadOutcome.Full)
                {
                    await store.RemoveFileUploadsAsync(done);
                    return new FileSyncResult(uploaded, true, refused);
                }

                // Not there yet stays on the list until its record has reached the server, and so does a
                // file the server won't take. So does one deleted on another device while its record here is
                // newer, for example put back and then refused for its details. Everything else is final:
                // sent, gone from this device, or deleted on another one.
                if (outcome == UploadOutcome.Refused)
                {
                    refusals.Add(collectionId, id);
                    refused++;
                }
                else if (outcome == UploadOutcome.NotYet
                    || outcome == UploadOutcome.Forbidden || outcome == UploadOutcome.Gone && await store.IsFilePendingAsync(id))
                    refusals.TurnedAwayForRecord(collectionId, id);
                else
                    done.Add(id);
                if (outcome == UploadOutcome.Uploaded)
                    uploaded++;
            }

            await store.RemoveFileUploadsAsync(done);
            if (batch.Count < FileRules.BatchSize)
                break;
        }

        return new FileSyncResult(uploaded, false, refused);
    }
}
