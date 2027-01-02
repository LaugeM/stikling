using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.Mvc.Testing;
using Stikling.Api.Sync;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

/// <summary>What the API answers an Android app that is too old.</summary>
[Collection(ApiCollection.Access)]
public class AndroidVersionTests(ApiFactory api, AndroidVersionTests.LowestVersionHost lowest)
    : IClassFixture<AndroidVersionTests.LowestVersionHost>
{
    /// <summary>
    /// One host with a lowest version for every test in the class, since the settings are the same for
    /// all of them and starting one costs a host each time. It is made on the first test that asks,
    /// because xUnit makes a class fixture before it hands the collection's own fixture to the test.
    /// </summary>
    public sealed class LowestVersionHost : IDisposable
    {
        private readonly object gate = new();
        private WebApplicationFactory<Program>? host;

        public WebApplicationFactory<Program> For(ApiFactory api)
        {
            lock (gate)
                return host ??= api.InEnvironment("Testing", new() { [AndroidVersion.Minimum] = "5" });
        }

        public void Dispose()
        {
            lock (gate)
                host?.Dispose();
        }
    }

    private static HttpRequestMessage Request(HttpMethod method, string path, string token, string? version)
    {
        var request = new HttpRequestMessage(method, path);
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        if (version is not null)
            Assert.True(request.Headers.TryAddWithoutValidation(AndroidVersion.Header, version));
        return request;
    }

    [Fact]
    public async Task A_version_below_the_lowest_is_told_to_update_and_nothing_is_saved()
    {
        var client = lowest.For(api).CreateClient();
        var token = api.TokenFor(ApiFactory.NewClerkUserId());
        var me = await (await client.SendAsync(Request(HttpMethod.Get, "/me", token, "5"))).Content.ReadFromJsonAsync<MeResponse>(ApiFactory.Json);
        var records = $"/collections/{me!.Collections.Single().Id}/records";
        var plant = new SyncRecord("plants", JsonSerializer.SerializeToElement(
            new { id = Guid.NewGuid(), updatedAt = DateTimeOffset.UtcNow, nickname = "Monstera" }, ApiFactory.Json));

        var push = Request(HttpMethod.Post, records, token, "4");
        push.Content = JsonContent.Create(new PushRequest([plant]), options: ApiFactory.Json);
        var refused = await client.SendAsync(push);

        Assert.Equal(HttpStatusCode.UpgradeRequired, refused.StatusCode);
        Assert.Equal(426, (await refused.Content.ReadFromJsonAsync<ProblemDetails>())!.Status);
        var saved = await (await client.SendAsync(Request(HttpMethod.Get, records + "?after=0", token, null)))
            .Content.ReadFromJsonAsync<PullResponse>(ApiFactory.Json);
        Assert.Empty(saved!.Records);
    }

    [Theory]
    [InlineData("5")]
    [InlineData("12")]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("-1")]
    [InlineData("1.0")]
    [InlineData("99999999999999999999")]
    public async Task A_new_enough_version_or_none_that_can_be_read_is_let_through(string? version)
    {
        var response = await lowest.For(api).CreateClient().SendAsync(
            Request(HttpMethod.Get, "/me", api.TokenFor(ApiFactory.NewClerkUserId()), version));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    [Fact]
    public async Task Every_version_is_accepted_until_a_lowest_is_set()
    {
        var response = await api.CreateClient().SendAsync(
            Request(HttpMethod.Get, "/me", api.TokenFor(ApiFactory.NewClerkUserId()), "0"));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }
}
