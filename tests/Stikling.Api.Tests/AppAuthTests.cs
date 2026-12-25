using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Routing;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Api.Auth;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

/// <summary>
/// The Android app's sign-in: Clerk's access tokens for the app's audience, issued to the app's own
/// client, on /me and /collections and nowhere else.
/// </summary>
[Collection(ApiCollection.Access)]
public class AppAuthTests(ApiFactory api)
{
    private HttpClient ClientWith(string token)
    {
        var client = api.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", token);
        return client;
    }

    /// <summary>Signs in with the app and returns the client and the person's own collection.</summary>
    private async Task<(HttpClient Client, Guid CollectionId)> SignInWithTheApp(string clerkUserId)
    {
        var client = ClientWith(api.AppTokenFor(clerkUserId));
        var me = await client.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        return (client, Assert.Single(me!.Collections).Id);
    }

    [Fact]
    public async Task The_apps_token_is_taken_on_me_and_its_collections()
    {
        var (client, collectionId) = await SignInWithTheApp(ApiFactory.NewClerkUserId());

        Assert.True((await client.GetAsync("/me/settings")).IsSuccessStatusCode);
        Assert.Equal(HttpStatusCode.OK, (await client.GetAsync($"/collections/{collectionId}/records?after=0")).StatusCode);
    }

    [Fact]
    public async Task The_app_and_the_web_app_are_the_same_person()
    {
        var clerkUserId = ApiFactory.NewClerkUserId();
        var app = await ClientWith(api.AppTokenFor(clerkUserId)).GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        var web = await api.ClientFor(clerkUserId).GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);

        Assert.Equal(app!.PersonId, web!.PersonId);
    }

    [Fact]
    public async Task A_web_session_token_still_works()
    {
        var web = api.ClientFor(ApiFactory.NewClerkUserId());
        var me = await web.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        var collectionId = Assert.Single(me!.Collections).Id;

        Assert.True((await web.GetAsync("/me/settings")).IsSuccessStatusCode);
        Assert.Equal(HttpStatusCode.OK, (await web.GetAsync($"/collections/{collectionId}/records?after=0")).StatusCode);
    }

    [Fact]
    public async Task An_mcp_token_is_turned_away()
    {
        var clerkUserId = ApiFactory.NewClerkUserId();
        var (_, collectionId) = await SignInWithTheApp(clerkUserId);
        var mcp = ClientWith(api.McpTokenFor(clerkUserId));

        Assert.Equal(HttpStatusCode.Unauthorized, (await mcp.GetAsync("/me")).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await mcp.GetAsync($"/collections/{collectionId}/records?after=0")).StatusCode);
    }

    [Theory]
    [InlineData("another-client")]
    [InlineData("TEST-ANDROID-CLIENT")]
    [InlineData("")]
    [InlineData(null)]
    public async Task A_token_for_the_apps_audience_from_another_client_is_turned_away(string? clientId)
    {
        // Any Clerk OAuth client can ask for the app's audience, the ones /mcp registers too
        var clerkUserId = ApiFactory.NewClerkUserId();
        var (_, collectionId) = await SignInWithTheApp(clerkUserId);
        var client = ClientWith(api.AppTokenFor(clerkUserId, clientId: clientId));

        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync("/me")).StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync($"/collections/{collectionId}/records?after=0")).StatusCode);
    }

    [Fact]
    public async Task A_token_from_the_apps_client_for_another_audience_is_turned_away()
    {
        var client = ClientWith(api.AppTokenFor(ApiFactory.NewClerkUserId(), audience: ApiFactory.McpResource));

        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync("/me")).StatusCode);
    }

    [Fact]
    public async Task A_token_that_is_not_an_access_token_is_turned_away()
    {
        var client = ClientWith(api.AppTokenFor(ApiFactory.NewClerkUserId(), type: "JWT"));

        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync("/me")).StatusCode);
    }

    [Fact]
    public async Task The_apps_token_is_not_taken_outside_me_and_collections()
    {
        var client = ClientWith(api.AppTokenFor(ApiFactory.NewClerkUserId()));

        var accept = await client.PostAsync("/invites/AAAAAAAAAAAAAAAAAAAAAA/accept", null);
        using var mcp = new HttpRequestMessage(HttpMethod.Post, "/mcp")
        {
            Content = new StringContent("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""", Encoding.UTF8, "application/json"),
        };
        mcp.Headers.Accept.ParseAdd("application/json");
        mcp.Headers.Accept.ParseAdd("text/event-stream");

        Assert.Equal(HttpStatusCode.Unauthorized, accept.StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, (await client.SendAsync(mcp)).StatusCode);
    }

    [Fact]
    public async Task A_deleted_account_is_turned_away()
    {
        var (client, collectionId) = await SignInWithTheApp(ApiFactory.NewClerkUserId());
        Assert.Equal(HttpStatusCode.NoContent, (await client.DeleteAsync("/me")).StatusCode);

        Assert.Equal(HttpStatusCode.Gone, (await client.GetAsync("/me")).StatusCode);
        Assert.Equal(HttpStatusCode.Gone, (await client.GetAsync("/me/settings")).StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, (await client.GetAsync($"/collections/{collectionId}/records?after=0")).StatusCode);
    }

    [Fact]
    public async Task The_app_and_the_web_app_share_one_request_limit()
    {
        using var factory = api.InEnvironment("Testing", new() { ["RequestLimits:Burst"] = "4", ["RequestLimits:PerMinute"] = "1" });
        var clerkUserId = ApiFactory.NewClerkUserId();
        var app = factory.CreateClient();
        app.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", api.AppTokenFor(clerkUserId));
        var web = factory.CreateClient();
        web.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", api.TokenFor(clerkUserId));

        var statuses = new List<HttpStatusCode>();
        for (var i = 0; i < 3; i++)
            statuses.Add((await app.GetAsync("/me")).StatusCode);
        for (var i = 0; i < 3; i++)
            statuses.Add((await web.GetAsync("/me")).StatusCode);

        Assert.Equal(4, statuses.Count(s => s == HttpStatusCode.OK));
        Assert.Equal(2, statuses.Count(s => s == HttpStatusCode.TooManyRequests));
    }

    [Fact]
    public async Task Without_a_client_id_set_no_app_token_is_taken()
    {
        using var factory = api.InEnvironment("Testing", new() { ["Clerk:AndroidClientId"] = "" });
        var client = factory.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", api.AppTokenFor(ApiFactory.NewClerkUserId()));

        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync("/me")).StatusCode);
    }

    [Fact]
    public async Task Every_endpoint_under_me_and_collections_takes_the_apps_token_and_no_other_does()
    {
        var policies = api.Services.GetRequiredService<IAuthorizationPolicyProvider>();
        var wrong = new List<string>();

        foreach (var endpoint in api.Services.GetRequiredService<EndpointDataSource>().Endpoints.OfType<RouteEndpoint>())
        {
            var route = endpoint.RoutePattern.RawText ?? "";
            var forTheApp = route == "/me" || route.StartsWith("/me/", StringComparison.Ordinal) || route.StartsWith("/collections/", StringComparison.Ordinal);

            var policy = await AuthorizationPolicy.CombineAsync(
                policies,
                endpoint.Metadata.GetOrderedMetadata<IAuthorizeData>(),
                endpoint.Metadata.GetOrderedMetadata<AuthorizationPolicy>());
            var takesTheApp = policy?.AuthenticationSchemes.Contains(ClerkAuthentication.AppScheme) == true;

            if (takesTheApp != forTheApp)
                wrong.Add($"{endpoint.DisplayName} ({route})");
        }

        Assert.Empty(wrong);
    }
}
