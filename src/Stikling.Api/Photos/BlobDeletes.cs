using Azure.Storage.Blobs;

namespace Stikling.Api.Photos;

/// <summary>
/// Deletes many blobs at the same time. Each delete is a short request that mostly waits on Blob
/// Storage, so one after another a large collection takes minutes to erase. It is bounded, since the
/// API runs on a quarter of a processor.
/// </summary>
internal static class BlobDeletes
{
    /// <summary>How many deletes are on their way at the same time.</summary>
    public const int Parallelism = 16;

    /// <summary>How long one try gets, so a connection that has stalled doesn't hold up the rest for minutes.</summary>
    public static readonly TimeSpan TryTimeout = TimeSpan.FromSeconds(10);

    private const int Tries = 3;

    // Never cancelled by the caller: a delete goes on when the person who asked closes the app
    public static ParallelOptions Options => new() { MaxDegreeOfParallelism = Parallelism };

    /// <summary>
    /// Deletes one blob, and is fine with one that is already gone. Throws a <see cref="TimeoutException"/>
    /// when storage never answers. <paramref name="ready"/> runs first in each try and shares its time limit.
    /// </summary>
    public static async Task DeleteAsync(
        BlobContainerClient container, string name, CancellationToken cancellationToken, Func<CancellationToken, Task>? ready = null)
    {
        for (var attempt = 1; ; attempt++)
        {
            using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            limit.CancelAfter(TryTimeout);
            try
            {
                if (ready is not null)
                    await ready(limit.Token);
                await container.GetBlobClient(name).DeleteIfExistsAsync(cancellationToken: limit.Token);
                return;
            }
            catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested)
            {
                if (attempt == Tries)
                    throw new TimeoutException("Blob Storage took too long to delete a blob.");
            }
        }
    }
}
