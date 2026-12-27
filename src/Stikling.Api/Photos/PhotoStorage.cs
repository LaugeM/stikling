using Azure;
using Azure.Storage.Blobs;
using Azure.Storage.Blobs.Models;
using Stikling.Api.Data;
using Stikling.Core.Sync;

namespace Stikling.Api.Photos;

public sealed class PhotoOptions
{
    /// <summary>How much space one collection's photo images may take on the server.</summary>
    public long MaxBytesPerCollection { get; set; } = 1024L * 1024 * 1024;
}

/// <summary>
/// The photo images in Blob Storage, one blob per image, under the collection's id. <see cref="PhotoImage"/>
/// rows say which images are there and which blob each is in. Each upload goes to a blob of its own
/// (<see cref="NewBlobName"/>), so an upload that is turned away never overwrites the image already
/// kept. Images sent before that are in the blob <see cref="LegacyBlobName"/> names, which is what a
/// row without a <see cref="PhotoImage.BlobName"/> points at. Locally that's Azurite in Docker.
/// </summary>
public sealed class PhotoStorage(BlobServiceClient blobs, ILogger<PhotoStorage> logger)
{
    public const string ContainerName = "photos";

    private readonly BlobContainerClient container = blobs.GetBlobContainerClient(ContainerName);
    private volatile bool ready;

    /// <summary>Where an image was kept before each upload got a blob of its own.</summary>
    public static string LegacyBlobName(Guid collectionId, Guid photoId, PhotoSize size) =>
        $"{collectionId}/{photoId}/{size.PathName()}";

    /// <summary>A blob nobody has used, for one upload of an image. It starts like the legacy name, under the collection's id.</summary>
    public static string NewBlobName(Guid collectionId, Guid photoId, PhotoSize size) =>
        $"{LegacyBlobName(collectionId, photoId, size)}-{Guid.NewGuid():N}";

    /// <summary>The blob the row's image is in.</summary>
    public static string BlobNameOf(PhotoImage image) =>
        image.BlobName ?? LegacyBlobName(image.CollectionId, image.PhotoId, image.Size);

    public async Task SaveAsync(string blobName, BinaryData image, CancellationToken cancellationToken = default)
    {
        await ReadyAsync(cancellationToken);
        await container.GetBlobClient(blobName).UploadAsync(image, overwrite: true, cancellationToken);
    }

    /// <summary>The image, or null when it isn't there.</summary>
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

    /// <summary>Whether any blob of this image is kept, under its legacy name or an upload's own.</summary>
    public async Task<bool> AnyAsync(Guid collectionId, Guid photoId, PhotoSize size, CancellationToken cancellationToken = default)
    {
        await ReadyAsync(cancellationToken);
        await foreach (var _ in container.GetBlobsAsync(new GetBlobsOptions { Prefix = LegacyBlobName(collectionId, photoId, size) }, cancellationToken))
            return true;
        return false;
    }

    /// <summary>
    /// Deletes blobs that no row points at any more. One that can't be deleted now is logged and
    /// left behind rather than failing a change that is already saved. Without a row it no longer
    /// counts towards the collection's space, and the collection's prefix is erased with it.
    /// Never call it while the collection is locked, since it waits on Blob Storage.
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
                logger.LogWarning("A photo image could not be deleted from Blob Storage ({Status}). It is left behind.", e.Status);
            }
            catch (TimeoutException)
            {
                logger.LogWarning("A photo image could not be deleted from Blob Storage in time. It is left behind.");
            }
            // What the Azure client throws when every one of its own retries failed, as with no connection
            catch (AggregateException)
            {
                logger.LogWarning("A photo image could not be deleted since Blob Storage could not be reached. It is left behind.");
            }
        });
    }

    /// <summary>Deletes the images whose rows were just removed.</summary>
    public Task DeleteAsync(IEnumerable<PhotoImage> images) => DeleteAsync(images.Select(BlobNameOf).ToList());

    /// <summary>
    /// Deletes every blob of the collection, images and files, whether or not it still has a row. One that
    /// can't be deleted stops it with the error, so the caller knows there is something left.
    /// </summary>
    public async Task DeleteCollectionAsync(Guid collectionId)
    {
        await ReadyAsync(CancellationToken.None);
        await Parallel.ForEachAsync(
            container.GetBlobsAsync(new GetBlobsOptions { Prefix = $"{collectionId}/" }),
            BlobDeletes.Options,
            async (blob, cancel) => await BlobDeletes.DeleteAsync(container, blob.Name, cancel));
    }

    // The container is made the first time it's needed, so the API starts even if storage can't be reached
    private async Task ReadyAsync(CancellationToken cancellationToken)
    {
        if (ready)
            return;

        await container.CreateIfNotExistsAsync(cancellationToken: cancellationToken);
        ready = true;
    }
}
