using System.Net;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;

namespace Stikling.Api.Tests;

/// <summary>Who may call /mcp: Clerk's access tokens for it, and nothing else.</summary>
[Collection(ApiCollection.Access)]
public class McpAuthTests(ApiFactory api)
{
    private const string ListTools = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""";

    private async Task<HttpResponseMessage> PostMcpWith(string? token)
    {
        var client = api.CreateClient();
        if (token is not null)
            client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", token);

        using var request = new HttpRequestMessage(HttpMethod.Post, "/mcp")
        {
            Content = new StringContent(ListTools, Encoding.UTF8, "application/json"),
        };
        request.Headers.Accept.ParseAdd("application/json");
        request.Headers.Accept.ParseAdd("text/event-stream");
        return await client.SendAsync(request);
    }

    [Fact]
    public async Task The_apps_own_sign_in_turns_an_access_token_away()
    {
        var client = api.CreateClient();
        client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", api.McpTokenFor(ApiFactory.McpPilot));

        Assert.Equal(HttpStatusCode.Unauthorized, (await client.GetAsync("/me")).StatusCode);
    }

    [Fact]
    public async Task An_apps_session_token_is_not_taken_on_mcp()
    {
        using var response = await PostMcpWith(api.TokenFor(ApiFactory.McpPilot));
        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
    }

    [Fact]
    public async Task Without_a_token_mcp_says_where_the_metadata_is()
    {
        using var response = await PostMcpWith(null);

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
        var challenge = string.Join(" ", response.Headers.WwwAuthenticate.Select(h => h.ToString()));
        Assert.Contains("resource_metadata", challenge, StringComparison.Ordinal);
    }

    [Fact]
    public async Task The_protected_resource_metadata_names_the_resource_and_clerk()
    {
        using var response = await api.CreateClient().GetAsync("/.well-known/oauth-protected-resource/mcp");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);

        using var json = JsonDocument.Parse(await response.Content.ReadAsStringAsync());
        Assert.Equal(ApiFactory.McpResource, json.RootElement.GetProperty("resource").GetString()?.TrimEnd('/'));
        Assert.Contains(
            json.RootElement.GetProperty("authorization_servers").EnumerateArray(),
            server => server.GetString()?.TrimEnd('/') == ApiFactory.Issuer);
    }

    [Fact]
    public async Task A_token_for_another_audience_is_turned_away()
    {
        using var response = await PostMcpWith(api.McpTokenFor(ApiFactory.McpPilot, audience: "https://elsewhere.test/mcp"));
        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
    }

    [Fact]
    public async Task A_token_that_is_not_an_access_token_is_turned_away()
    {
        using var response = await PostMcpWith(api.McpTokenFor(ApiFactory.McpPilot, type: "JWT"));
        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
    }

    [Fact]
    public async Task A_token_without_the_read_scope_is_forbidden()
    {
        using var response = await PostMcpWith(api.McpTokenFor(ApiFactory.McpPilot, scope: "care:append"));
        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
    }

    [Fact]
    public async Task Someone_not_on_the_allow_list_is_forbidden_before_anything_is_made()
    {
        var stranger = ApiFactory.NewClerkUserId();

        using var response = await PostMcpWith(api.McpTokenFor(stranger));

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        await api.WithDbAsync(async db =>
            Assert.False(await db.People.AnyAsync(p => p.ClerkUserId == stranger)));
    }
}
