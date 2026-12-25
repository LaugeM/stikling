using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Azure.Storage.Blobs;
using Azure.Storage.Blobs.Models;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

/// <summary>How the bytes of photos and files are read, and what is left when they don't fit. The two share the code that reads them.</summary>
[Collection(ApiCollection.Name)]
public class UploadTests(ApiFactory api)
{
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    /// <summary>A body with no Content-Length, sent in chunks.</summary>
    private sealed class ChunkedContent(byte[] bytes) : HttpContent
    {
        protected override async Task SerializeToStreamAsync(Stream stream, TransportContext? context)
        {
            for (var at = 0; at < bytes.Length; at += 7000)
                await stream.WriteAsync(bytes.AsMemory(at, Math.Min(7000, bytes.Length - at)));
        }

        protected override bool TryComputeLength(out long length)
        {
            length = 0;
            return false;
        }
    }

    /// <summary>Bytes that start like a JPEG, which both photos and files may be, and differ all the way through.</summary>
    private static byte[] Jpeg(int length)
    {
        var bytes = new byte[length];
        new Random(length).NextBytes(bytes);
        new byte[] { 0xFF, 0xD8, 0xFF }.CopyTo(bytes, 0);
        return bytes;
    }

    /// <summary>A signed-in person with a record that is waiting for its bytes, and the address they go to.</summary>
    private async Task<(HttpClient Client, Guid CollectionId, string Path)> Waiting(string kind)
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());
        var collectionId = (await client.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json))!.Collections.Single().Id;
        return (client, collectionId, await Another(client, collectionId, kind));
    }

    private static async Task<string> Another(HttpClient client, Guid collectionId, string kind)
    {
        var id = Guid.NewGuid();
        var record = new SyncRecord(kind, JsonSerializer.SerializeToElement(
            new { id, createdAt = Monday, updatedAt = Monday, subjectType = "Plant", subjectId = Guid.NewGuid(), width = 1600, height = 1200 }, ApiFactory.Json));
        var sent = await client.PostAsJsonAsync($"/collections/{collectionId}/records", new PushRequest([record]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, sent.StatusCode);
        Assert.Empty((await sent.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!.Refused);
        return kind == SyncKinds.Photos ? $"/collections/{collectionId}/photos/{id}/full" : $"/collections/{collectionId}/files/{id}";
    }

    private async Task<int> BlobsIn(Guid collectionId)
    {
        var container = api.Services.GetRequiredService<BlobServiceClient>().GetBlobContainerClient(Photos.PhotoStorage.ContainerName);
        var count = 0;
        await foreach (var _ in container.GetBlobsAsync(new GetBlobsOptions { Prefix = $"{collectionId}/" }))
            count++;
        return count;
    }

    [Theory]
    [InlineData(SyncKinds.Photos)]
    [InlineData(SyncKinds.Files)]
    public async Task A_body_comes_back_as_it_was_sent_with_and_without_a_length(string kind)
    {
        var (client, collectionId, path) = await Waiting(kind);
        var other = await Another(client, collectionId, kind);
        var bytes = Jpeg(30_000);

        Assert.Equal(HttpStatusCode.NoContent, (await client.PutAsync(path, new ByteArrayContent(bytes))).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await client.PutAsync(other, new ChunkedContent(bytes))).StatusCode);

        Assert.Equal(bytes, await client.GetByteArrayAsync(path));
        Assert.Equal(bytes, await client.GetByteArrayAsync(other));
    }

    [Theory]
    [InlineData(SyncKinds.Photos, PhotoRules.MaxImageBytes)]
    [InlineData(SyncKinds.Files, FileRules.MaxFileBytes)]
    public async Task A_body_past_the_limit_is_turned_away_when_it_does_not_say_its_length(string kind, int limit)
    {
        var (client, collectionId, path) = await Waiting(kind);

        var response = await client.PutAsync(path, new ChunkedContent(Jpeg(limit + 1)));

        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, response.StatusCode);
        Assert.Equal(0, await BlobsIn(collectionId));
    }

    [Theory]
    [InlineData(SyncKinds.Photos, "The collection's photos have used all of their 0 MB.")]
    [InlineData(SyncKinds.Files, "The collection's photos and files have used all of their 0 MB.")]
    public async Task What_does_not_fit_is_refused_and_leaves_nothing_in_storage(string kind, string says)
    {
        var (client, collectionId, path) = await Waiting(kind);
        var tooMuch = await Another(client, collectionId, kind);
        Assert.Equal(HttpStatusCode.NoContent, (await client.PutAsync(path, new ByteArrayContent(Jpeg((int)ApiFactory.PhotoLimit - 100)))).StatusCode);

        var refused = await client.PutAsync(tooMuch, new ByteArrayContent(Jpeg(200)));

        Assert.Equal(HttpStatusCode.InsufficientStorage, refused.StatusCode);
        Assert.Equal(says, (await refused.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("detail").GetString());
        Assert.Equal(HttpStatusCode.NotFound, (await client.GetAsync(tooMuch)).StatusCode);
        Assert.Equal(1, await BlobsIn(collectionId));
    }
}
