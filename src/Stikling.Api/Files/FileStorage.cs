using Azure;
using Azure.Storage.Blobs;
using Azure.Storage.Blobs.Models;
using Stikling.Api.Data;
using Stikling.Api.Photos;

namespace Stikling.Api.Files;

/// <summary>
/// The bytes of attached files in Blob Storage, one blob each, in the photos container under
/// <c>{collectionId}/files/</c>. Sharing the container and the collection's prefix means
/// <see cref="PhotoStorage.DeleteCollectionAsync"/> erases them with the collection or the account.
/// <see cref="StoredFile"/> rows say which are there and which blob each is in. Like photos, each
/// upload goes to a blob of its own, and rows from before that point at <see cref="LegacyBlobName"/>.
/// </summary>
public sealed class FileStorage(BlobServiceClient blobs, ILogger<FileStorage> logger)
{
    private readonly BlobContainerClient container = blobs.GetBlobContainerClient(PhotoStorage.ContainerName);
    private volatile bool ready;

    /// <summary>Where a file was kept before each upload got a blob of its own.</summary>
    public static string LegacyBlobName(Guid collectionId, Guid fileId) => $"{collectionId}/files/{fileId}";

    /// <summary>A blob nobody has used, for one upload of a file.</summary>
    public static string NewBlobName(Guid collectionId, Guid fileId) => $"{LegacyBlobName(collectionId, fileId)}-{Guid.NewGuid():N}";

    /// <summary>The blob the row's bytes are in.</summary>
    public static string BlobNameOf(StoredFile file) => file.BlobName ?? LegacyBlobName(file.CollectionId, file.FileId);

    public async Task SaveAsync(string blobName, BinaryData bytes, CancellationToken cancellationToken = default)
    {
        await ReadyAsync(cancellationToken);
        await container.GetBlobClient(blobName).UploadAsync(bytes, overwrite: true, cancellationToken);
    }

    /// <summary>The bytes, or null when they aren't there.</summary>
    public async Task<Stream?> OpenAsync(string blobName, CancellationToken cancellationToken = default)
    {
        await ReadyAsync(cancellationToken);
        try
        {
            var download = await container.GetBlobClient(blobName).DownloadStreamingAsync(cancellationToken: cancellationToken);
            return download.Value.Content;
        }
        catch (RequestFailedException e) when (e.Status == StatusCodes.Status404NotFound)
        {
            return null;
        }
    }

    /// <summary>Whether any blob of this file is kept, under its legacy name or an upload's own.</summary>
    public async Task<bool> AnyAsync(Guid collectionId, Guid fileId, CancellationToken cancellationToken = default)
    {
        await ReadyAsync(cancellationToken);
        await foreach (var _ in container.GetBlobsAsync(new GetBlobsOptions { Prefix = LegacyBlobName(collectionId, fileId) }, cancellationToken))
            return true;
        return false;
    }

    /// <summary>
    /// Deletes blobs that no row points at any more. One that can't be deleted now is logged and left
    /// behind rather than failing a change that is already saved. Without its row it no longer counts
    /// towards the collection's space, and the collection's prefix is erased with it. Never call it
    /// while the collection is locked, since it waits on Blob Storage.
    /// </summary>
    public async Task DeleteAsync(IEnumerable<string> blobNames)
    {
        await Parallel.ForEachAsync(blobNames, BlobDeletes.Options, async (name, cancel) =>
        {
            try
            {
                await BlobDeletes.DeleteAsync(container, name, cancel, ReadyAsync);
            }
            catch (RequestFailedException e)
            {
                logger.LogWarning("An attached file could not be deleted from Blob Storage ({Status}). It is left behind.", e.Status);
            }
            catch (TimeoutException)
            {
                logger.LogWarning("An attached file could not be deleted from Blob Storage in time. It is left behind.");
            }
            // What the Azure client throws when every one of its own retries failed, as with no connection
            catch (AggregateException)
            {
                logger.LogWarning("An attached file could not be deleted since Blob Storage could not be reached. It is left behind.");
            }
        });
    }

    /// <summary>Deletes the bytes whose rows were just removed.</summary>
    public Task DeleteAsync(IEnumerable<StoredFile> files) => DeleteAsync(files.Select(BlobNameOf).ToList());

    private async Task ReadyAsync(CancellationToken cancellationToken)
    {
        if (ready)
            return;

        await container.CreateIfNotExistsAsync(cancellationToken: cancellationToken);
        ready = true;
    }
}
