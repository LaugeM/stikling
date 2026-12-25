using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using Microsoft.IdentityModel.Tokens;
using Stikling.Api.Data;

namespace Stikling.Api.Tests;

[Collection(ApiCollection.Access)]
public class AuthenticationTests(ApiFactory api)
{
    private async Task<HttpStatusCode> GetMeWith(string? token)
    {
        var client = api.CreateClient();
        if (token is not null)
            client.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", token);

        return (await client.GetAsync("/me")).StatusCode;
    }

    [Fact]
    public async Task A_valid_token_is_accepted()
    {
        Assert.Equal(HttpStatusCode.OK, await GetMeWith(api.TokenFor(ApiFactory.NewClerkUserId())));
    }

    [Fact]
    public async Task No_token_is_turned_away()
    {
        Assert.Equal(HttpStatusCode.Unauthorized, await GetMeWith(null));
    }

    [Fact]
    public async Task A_token_signed_with_another_key_is_turned_away()
    {
        var otherKey = new RsaSecurityKey(RSA.Create(2048)) { KeyId = "test" };
        Assert.Equal(HttpStatusCode.Unauthorized, await GetMeWith(api.TokenFor(ApiFactory.NewClerkUserId(), signingKey: otherKey)));
    }

    [Fact]
    public async Task A_token_from_another_issuer_is_turned_away()
    {
        Assert.Equal(HttpStatusCode.Unauthorized, await GetMeWith(api.TokenFor(ApiFactory.NewClerkUserId(), issuer: "https://someone-else.clerk.accounts.dev")));
    }

    [Fact]
    public async Task An_expired_token_is_turned_away()
    {
        Assert.Equal(HttpStatusCode.Unauthorized, await GetMeWith(api.TokenFor(ApiFactory.NewClerkUserId(), expires: DateTime.UtcNow.AddMinutes(-10))));
    }

    [Fact]
    public async Task A_token_issued_to_another_site_is_turned_away()
    {
        Assert.Equal(HttpStatusCode.Unauthorized, await GetMeWith(api.TokenFor(ApiFactory.NewClerkUserId(), authorizedParty: "https://example.com")));
    }

    [Fact]
    public async Task A_token_without_an_authorized_party_is_turned_away()
    {
        // The audience isn't checked, so azp is what ties a token to the app. Clerk sets it on every
        // token made in a browser, which is the only place the app runs
        Assert.Equal(HttpStatusCode.Unauthorized, await GetMeWith(api.TokenFor(ApiFactory.NewClerkUserId(), authorizedParty: null)));
    }

    [Theory]
    [InlineData("not-a-token")]
    [InlineData("e30.e30.e30")]
    [InlineData("eyJ.eyJ.sig")]
    [InlineData("!!!.###.$$$")]
    public async Task A_malformed_token_is_a_401_and_never_a_500(string token)
    {
        Assert.Equal(HttpStatusCode.Unauthorized, await GetMeWith(token));
    }

    [Fact]
    public async Task Health_live_answers_without_the_database()
    {
        var response = await api.CreateClient().GetAsync("/health/live");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    [Fact]
    public async Task Health_needs_no_token()
    {
        var response = await api.CreateClient().GetAsync("/health");

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    [Theory]
    [InlineData("/health")]
    [InlineData("/health/live")]
    public async Task Health_answers_its_status_and_the_commit_it_was_built_from(string path)
    {
        var response = await api.CreateClient().GetAsync(path);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("Healthy", await response.Content.ReadAsStringAsync());
        Assert.NotEmpty(HealthAnswer.Commit);
        Assert.Equal(HealthAnswer.Commit, Assert.Single(response.Headers.GetValues(HealthAnswer.CommitHeader)));
    }

    [Theory]
    [InlineData("2026.12.07+0123456789abcdef0123456789abcdef01234567", "0123456789abcdef0123456789abcdef01234567")]
    [InlineData("1.0.0", "")]
    [InlineData(null, "")]
    public void The_commit_is_what_follows_the_plus_in_the_version(string? version, string commit)
    {
        Assert.Equal(commit, HealthAnswer.CommitOf(version));
    }

    [Fact]
    public async Task The_app_may_call_the_api_from_its_own_origin()
    {
        var preflight = new HttpRequestMessage(HttpMethod.Options, "/me");
        preflight.Headers.Add("Origin", ApiFactory.AppOrigin);
        preflight.Headers.Add("Access-Control-Request-Method", "GET");
        preflight.Headers.Add("Access-Control-Request-Headers", "authorization");

        var response = await api.CreateClient().SendAsync(preflight);

        Assert.Equal(ApiFactory.AppOrigin, response.Headers.GetValues("Access-Control-Allow-Origin").Single());
    }

    [Fact]
    public async Task Other_sites_may_not_call_the_api()
    {
        var preflight = new HttpRequestMessage(HttpMethod.Options, "/me");
        preflight.Headers.Add("Origin", "https://example.com");
        preflight.Headers.Add("Access-Control-Request-Method", "GET");

        var response = await api.CreateClient().SendAsync(preflight);

        Assert.False(response.Headers.Contains("Access-Control-Allow-Origin"));
    }
}
