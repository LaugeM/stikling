using System.IO.Compression;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Stikling.Api.Sync;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

/// <summary>What the API compresses, and what it leaves alone. Also what it logs, which is the other thing that costs on every request.</summary>
[Collection(ApiCollection.Name)]
public class ResponseCompressionTests(ApiFactory api)
{
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    private async Task<(HttpClient Client, Guid CollectionId)> SignIn(string? clerkUserId = null)
    {
        var client = api.ClientFor(clerkUserId ?? ApiFactory.NewClerkUserId());
        var me = await client.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        return (client, me!.Collections.Single().Id);
    }

    private static async Task Push(HttpClient client, Guid collectionId, string kind, params object[] records)
    {
        var response = await client.PostAsJsonAsync($"/collections/{collectionId}/records",
            new PushRequest([.. records.Select(r => new SyncRecord(kind, JsonSerializer.SerializeToElement(r, ApiFactory.Json)))]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    private static HttpRequestMessage Asking(string path, string encoding)
    {
        var request = new HttpRequestMessage(HttpMethod.Get, path);
        request.Headers.AcceptEncoding.ParseAdd(encoding);
        return request;
    }

    [Theory]
    [InlineData("gzip, deflate, br", "br")]
    [InlineData("gzip", "gzip")]
    public async Task Records_are_compressed_for_a_caller_that_takes_it_and_say_the_same(string accepts, string encoding)
    {
        var (client, collectionId) = await SignIn();
        await Push(client, collectionId, "plants",
            [.. Enumerable.Range(0, 50).Select(n => new { id = Guid.NewGuid(), createdAt = Monday, updatedAt = Monday, nickname = $"Mona {n}" })]);
        var path = $"/collections/{collectionId}/records?after=0";
        var plain = await client.GetAsync(path);

        // As it comes in through the ingress, which is over HTTPS
        var request = Asking(path, accepts);
        request.Headers.Add("X-Forwarded-Proto", "https");
        var compressed = await client.SendAsync(request);

        Assert.Equal(HttpStatusCode.OK, compressed.StatusCode);
        Assert.Empty(plain.Content.Headers.ContentEncoding);
        Assert.Equal(encoding, Assert.Single(compressed.Content.Headers.ContentEncoding));
        Assert.Equal("application/json", compressed.Content.Headers.ContentType?.MediaType);
        Assert.Contains("Accept-Encoding", compressed.Headers.Vary);

        var bytes = await compressed.Content.ReadAsByteArrayAsync();
        var expected = await plain.Content.ReadAsStringAsync();
        Assert.True(bytes.Length < Encoding.UTF8.GetByteCount(expected) / 2, $"{bytes.Length} bytes");
        await using Stream stream = encoding == "br"
            ? new BrotliStream(new MemoryStream(bytes), CompressionMode.Decompress)
            : new GZipStream(new MemoryStream(bytes), CompressionMode.Decompress);
        using var reader = new StreamReader(stream);
        Assert.Equal(expected, await reader.ReadToEndAsync());
    }

    [Fact]
    public async Task A_photo_is_not_compressed_again()
    {
        var (client, collectionId) = await SignIn();
        var id = Guid.NewGuid();
        await Push(client, collectionId, SyncKinds.Photos,
            new { id, createdAt = Monday, updatedAt = Monday, subjectType = "Plant", subjectId = Guid.NewGuid(), width = 1600, height = 1200 });
        var image = new byte[5000];
        new byte[] { 0xFF, 0xD8, 0xFF }.CopyTo(image, 0);
        var path = $"/collections/{collectionId}/photos/{id}/full";
        Assert.Equal(HttpStatusCode.NoContent, (await client.PutAsync(path, new ByteArrayContent(image))).StatusCode);

        var response = await client.SendAsync(Asking(path, "gzip, br"));

        Assert.Empty(response.Content.Headers.ContentEncoding);
        Assert.Equal(image, await response.Content.ReadAsByteArrayAsync());
    }

    [Fact]
    public async Task An_event_stream_from_mcp_is_not_compressed()
    {
        await SignIn(ApiFactory.McpPilot);
        var request = new HttpRequestMessage(HttpMethod.Post, "/mcp")
        {
            Content = new StringContent("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""", Encoding.UTF8, "application/json"),
        };
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", api.McpTokenFor(ApiFactory.McpPilot));
        request.Headers.Accept.ParseAdd("application/json");
        request.Headers.Accept.ParseAdd("text/event-stream");
        request.Headers.AcceptEncoding.ParseAdd("gzip, br");

        var response = await api.CreateClient().SendAsync(request);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("text/event-stream", response.Content.Headers.ContentType?.MediaType);
        // The MCP library says itself that the stream is sent as it is
        Assert.Equal("identity", Assert.Single(response.Content.Headers.ContentEncoding));
        Assert.Contains("find_plant", await response.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task An_event_arrives_while_the_stream_is_still_open()
    {
        var release = new TaskCompletionSource();
        var builder = WebApplication.CreateBuilder();
        builder.WebHost.UseTestServer();
        builder.Services.AddAnswerCompression();
        await using var app = builder.Build();
        app.UseResponseCompression();
        app.MapGet("/events", async (HttpContext http) =>
        {
            http.Response.ContentType = "text/event-stream";
            await http.Response.WriteAsync("data: first\n\n");
            await http.Response.Body.FlushAsync();
            await release.Task;
            await http.Response.WriteAsync("data: second\n\n");
        });
        await app.StartAsync();

        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        using var response = await app.GetTestClient().SendAsync(
            Asking("/events", "gzip, br"), HttpCompletionOption.ResponseHeadersRead, timeout.Token);
        using var reader = new StreamReader(await response.Content.ReadAsStreamAsync(timeout.Token));

        Assert.Empty(response.Content.Headers.ContentEncoding);
        Assert.Equal("data: first", await reader.ReadLineAsync(timeout.Token));
        release.SetResult();
        Assert.Contains("data: second", await reader.ReadToEndAsync(timeout.Token));
    }

    [Fact]
    public void Queries_are_not_logged_but_failed_ones_and_migrations_are()
    {
        var loggers = api.Services.GetRequiredService<ILoggerFactory>();

        var queries = loggers.CreateLogger("Microsoft.EntityFrameworkCore.Database.Command");
        Assert.False(queries.IsEnabled(LogLevel.Information));
        Assert.True(queries.IsEnabled(LogLevel.Error));
        Assert.True(loggers.CreateLogger("Microsoft.EntityFrameworkCore.Migrations").IsEnabled(LogLevel.Information));
    }
}
