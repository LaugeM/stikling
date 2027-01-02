using System.Net;
using System.Net.Http.Headers;
using Microsoft.AspNetCore.Mvc.Testing;

namespace Stikling.Api.Tests;

[Collection(ApiCollection.Name)]
public class RequestLimitTests(ApiFactory api, RequestLimitTests.LimitedHost limited)
    : IClassFixture<RequestLimitTests.LimitedHost>
{
    private const int Burst = 3;

    /// <summary>
    /// One host with the small burst for the two tests that use it. Both ask with a person of their
    /// own, so they don't share a bucket, and the bucket of the burst is per person. It is made on the
    /// first test that asks, since xUnit makes a class fixture before it hands the collection's
    /// fixture to the test.
    /// </summary>
    public sealed class LimitedHost : IDisposable
    {
        private readonly object gate = new();
        private WebApplicationFactory<Program>? host;

        public WebApplicationFactory<Program> For(ApiFactory api)
        {
            lock (gate)
                return host ??= api.InEnvironment("Testing", new()
                {
                    ["RequestLimits:Burst"] = Burst.ToString(),
                    ["RequestLimits:PerMinute"] = "1",
                });
        }

        public void Dispose()
        {
            lock (gate)
                host?.Dispose();
        }
    }

    private HttpClient ClientFor(WebApplicationFactory<Program> server, string clerkUserId)
    {
        var client = server.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", api.TokenFor(clerkUserId));
        return client;
    }

    private static async Task<List<HttpResponseMessage>> GetMeTimes(HttpClient client, int times)
    {
        var responses = new List<HttpResponseMessage>();
        for (var i = 0; i < times; i++)
            responses.Add(await client.GetAsync("/me"));
        return responses;
    }

    [Fact]
    public async Task Too_many_requests_at_once_are_answered_with_when_to_try_again()
    {
        using var client = ClientFor(limited.For(api), ApiFactory.NewClerkUserId());

        var responses = await GetMeTimes(client, Burst + 5);

        Assert.All(responses.Take(Burst), r => Assert.Equal(HttpStatusCode.OK, r.StatusCode));
        var refused = responses.FirstOrDefault(r => r.StatusCode == HttpStatusCode.TooManyRequests);
        Assert.NotNull(refused);
        Assert.True(refused.Headers.RetryAfter?.Delta >= TimeSpan.FromSeconds(1));
    }

    [Fact]
    public async Task One_person_going_over_the_limit_doesnt_slow_down_anyone_else()
    {
        var server = limited.For(api);
        using var first = ClientFor(server, ApiFactory.NewClerkUserId());
        using var second = ClientFor(server, ApiFactory.NewClerkUserId());
        await GetMeTimes(first, Burst + 5);

        var someoneElse = await GetMeTimes(second, Burst);

        Assert.All(someoneElse, r => Assert.Equal(HttpStatusCode.OK, r.StatusCode));
    }

    [Fact]
    public async Task Calendar_links_have_a_bucket_of_their_own_for_each_address()
    {
        using var server = api.InEnvironment("Testing", new()
        {
            ["RequestLimits:CalendarBurst"] = "3",
            ["RequestLimits:CalendarPerMinute"] = "1",
        });
        using var client = server.CreateClient();
        var wrong = $"/calendar/{new string('a', 43)}.ics";

        var responses = new List<HttpResponseMessage>();
        for (var i = 0; i < 6; i++)
            responses.Add(await client.GetAsync(wrong));

        Assert.All(responses.Take(3), r => Assert.Equal(HttpStatusCode.NotFound, r.StatusCode));
        Assert.Contains(responses, r => r.StatusCode == HttpStatusCode.TooManyRequests);
        // The health check is not in the bucket
        Assert.NotEqual(HttpStatusCode.TooManyRequests, (await client.GetAsync("/health")).StatusCode);
    }

    [Fact]
    public async Task Invite_previews_without_a_sign_in_have_a_bucket_of_their_own_for_each_address()
    {
        using var server = api.InEnvironment("Testing", new()
        {
            ["RequestLimits:InviteBurst"] = "3",
            ["RequestLimits:InvitePerMinute"] = "1",
        });
        using var client = server.CreateClient();
        var wrong = $"/invites/{new string('a', 22)}";

        var responses = new List<HttpResponseMessage>();
        for (var i = 0; i < 6; i++)
            responses.Add(await client.GetAsync(wrong));

        Assert.All(responses.Take(3), r => Assert.Equal(HttpStatusCode.NotFound, r.StatusCode));
        Assert.Contains(responses, r => r.StatusCode == HttpStatusCode.TooManyRequests);
        // A signed-in person's previews count against their own bucket instead
        using var signedIn = ClientFor(server, ApiFactory.NewClerkUserId());
        Assert.Equal(HttpStatusCode.NotFound, (await signedIn.GetAsync(wrong)).StatusCode);
    }

    [Fact]
    public async Task The_health_check_has_a_bucket_of_its_own_and_the_live_check_is_never_limited()
    {
        using var server = api.InEnvironment("Testing", new()
        {
            ["RequestLimits:HealthBurst"] = "3",
            ["RequestLimits:HealthPerMinute"] = "1",
        });
        using var client = server.CreateClient();

        var responses = new List<HttpResponseMessage>();
        for (var i = 0; i < 6; i++)
            responses.Add(await client.GetAsync("/health"));

        Assert.All(responses.Take(3), r => Assert.Equal(HttpStatusCode.OK, r.StatusCode));
        Assert.Contains(responses, r => r.StatusCode == HttpStatusCode.TooManyRequests);
        for (var i = 0; i < 10; i++)
            Assert.Equal(HttpStatusCode.OK, (await client.GetAsync("/health/live")).StatusCode);
    }

    [Fact]
    public async Task A_person_signed_in_gets_the_tighter_bucket_of_a_costly_path_too()
    {
        using var server = api.InEnvironment("Testing", new()
        {
            ["RequestLimits:InviteBurst"] = "2",
            ["RequestLimits:InvitePerMinute"] = "1",
        });
        using var client = ClientFor(server, ApiFactory.NewClerkUserId());
        var wrong = $"/invites/{new string('b', 22)}";

        var responses = new List<HttpResponseMessage>();
        for (var i = 0; i < 5; i++)
            responses.Add(await client.GetAsync(wrong));

        Assert.All(responses.Take(2), r => Assert.Equal(HttpStatusCode.NotFound, r.StatusCode));
        Assert.Contains(responses, r => r.StatusCode == HttpStatusCode.TooManyRequests);
        // Everything else they send still has room
        Assert.Equal(HttpStatusCode.OK, (await client.GetAsync("/me")).StatusCode);
    }

    [Fact]
    public async Task Downloads_of_data_have_a_bucket_for_each_person()
    {
        using var server = api.InEnvironment("Testing", new()
        {
            ["RequestLimits:ExportBurst"] = "1",
            ["RequestLimits:ExportPerMinute"] = "1",
        });
        using var client = ClientFor(server, ApiFactory.NewClerkUserId());
        Assert.Equal(HttpStatusCode.OK, (await client.GetAsync("/me")).StatusCode);

        var first = await client.PostAsync("/me/export", null);
        var second = await client.PostAsync("/me/export", null);

        Assert.Equal(HttpStatusCode.OK, first.StatusCode);
        Assert.Equal(HttpStatusCode.TooManyRequests, second.StatusCode);
    }

    [Theory]
    [InlineData(90, 1, 0.667)]
    [InlineData(60, 1, 1.0)]
    [InlineData(300, 1, 0.2)]
    [InlineData(600, 1, 0.1)]
    [InlineData(1200, 2, 0.1)]
    [InlineData(1, 1, 60.0)]
    public void A_rate_a_minute_is_kept_without_rounding_to_whole_seconds(int perMinute, int tokens, double seconds)
    {
        var bucket = Stikling.Api.Auth.RequestLimits.Bucket(10, perMinute);

        Assert.Equal(tokens, bucket.TokensPerPeriod);
        Assert.Equal(seconds, bucket.ReplenishmentPeriod.TotalSeconds, precision: 3);
        // What it adds up to in a minute is the rate asked for
        Assert.Equal(perMinute, tokens * 60 / bucket.ReplenishmentPeriod.TotalSeconds, precision: 0);
    }
}
