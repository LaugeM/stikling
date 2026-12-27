using Azure.Storage.Blobs;
using Microsoft.Extensions.Logging.Abstractions;
using Stikling.Api.Files;
using Stikling.Api.Photos;

namespace Stikling.Api.Tests;

// Deleting a blob comes after the change is saved, so it may never fail the request
public class BlobDeleteTests
{
    // Nothing listens on port 1. With a retry, the client wraps the failures in an AggregateException
    private static BlobServiceClient Unreachable()
    {
        var options = new BlobClientOptions();
        options.Retry.MaxRetries = 1;
        options.Retry.Delay = TimeSpan.FromMilliseconds(1);
        return new BlobServiceClient(new Uri("http://127.0.0.1:1/devstoreaccount1"), options);
    }

    [Fact]
    public Task A_photo_image_that_cannot_be_reached_is_left_behind() =>
        new PhotoStorage(Unreachable(), NullLogger<PhotoStorage>.Instance).DeleteAsync(["a-blob"]);

    [Fact]
    public Task An_attached_file_that_cannot_be_reached_is_left_behind() =>
        new FileStorage(Unreachable(), NullLogger<FileStorage>.Instance).DeleteAsync(["a-blob"]);
}
