using System.Security.Claims;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.Extensions.Options;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Tokens;
using Stikling.Api.Mcp;

namespace Stikling.Api.Auth;

/// <summary>
/// Checks Clerk's tokens with ASP.NET Core's own JWT bearer authentication. Clerk publishes an
/// OpenID configuration at its Frontend API URL, so the issuer and signing keys come from there.
/// There are three schemes: the web app's session tokens (the default), the Android app's OAuth
/// access tokens (<see cref="AppScheme"/>) and the access tokens for <c>/mcp</c> (<see cref="McpScheme"/>).
/// </summary>
public static class ClerkAuthentication
{
    /// <summary>The origin the token was issued to. Clerk's docs say to check it.</summary>
    public const string AuthorizedPartyClaim = "azp";

    /// <summary>
    /// The scheme for the OAuth access tokens Clerk issues to ChatGPT or Claude for <c>/mcp</c>. Only
    /// <c>/mcp</c> asks for it, and the app's own scheme turns those tokens away.
    /// </summary>
    public const string McpScheme = "McpBearer";

    /// <summary>
    /// The scheme for the OAuth access tokens Clerk issues to the Android app. Only <c>/me</c> and
    /// <c>/collections</c> take it, through <see cref="SignedInPolicy"/> and the collection policies.
    /// </summary>
    public const string AppScheme = "AppBearer";

    /// <summary>
    /// The audience the Android app asks Clerk for, as the <c>resource</c> of its sign-in. Clerk puts any
    /// <c>resource</c> a client asks for in <c>aud</c>, so the client id is checked as well.
    /// </summary>
    public const string AppAudience = "https://api.stikling.app/app";

    /// <summary>The claim in an OAuth access token that names the client it was issued to.</summary>
    public const string ClientIdClaim = "client_id";

    /// <summary>
    /// The policy on <c>/me</c> and everything under it: signed in on the web app or in the Android app.
    /// Other endpoints that need a sign-in use the default policy, which only takes the web app's tokens.
    /// </summary>
    public const string SignedInPolicy = "signed-in";

    /// <summary>The schemes <c>/me</c> and <c>/collections</c> take: the web app's and the Android app's.</summary>
    public static readonly string[] AppSchemes = [JwtBearerDefaults.AuthenticationScheme, AppScheme];

    /// <summary>The <c>typ</c> of an OAuth access token (RFC 9068). Clerk's session tokens have another.</summary>
    public const string AccessTokenType = "at+jwt";

    public static IServiceCollection AddClerkAuthentication(this IServiceCollection services)
    {
        services.AddOptions<ClerkOptions>()
            .BindConfiguration(ClerkOptions.Section)
            .ValidateDataAnnotations()
            .ValidateOnStart();

        services.AddOptions<AppOrigins>()
            .Configure<IConfiguration>((origins, config) => origins.Origins = AppOrigins.From(config))
            .ValidateDataAnnotations()
            .ValidateOnStart();

        services.AddAuthentication(JwtBearerDefaults.AuthenticationScheme).AddJwtBearer();

        services.AddOptions<JwtBearerOptions>(JwtBearerDefaults.AuthenticationScheme)
            .Configure<IOptions<ClerkOptions>, IOptions<AppOrigins>>((jwt, clerk, origins) =>
            {
                jwt.Authority = clerk.Value.Authority;
                jwt.MapInboundClaims = false;

                // Clerk's session tokens have no audience. The azp check below does that job, and requires it.
                jwt.TokenValidationParameters.ValidateAudience = false;
                jwt.TokenValidationParameters.NameClaimType = "sub";

                jwt.Events = new JwtBearerEvents
                {
                    // An OAuth access token is for the Android app's scheme or /mcp's, so it isn't checked here at all.
                    // The check below still turns one away should it get through.
                    OnMessageReceived = context =>
                    {
                        if (HasAccessToken(context.Request))
                            context.NoResult();
                        return Task.CompletedTask;
                    },
                    OnTokenValidated = context =>
                    {
                        if (IsAccessToken(context))
                            context.Fail("An OAuth access token is only taken by the schemes for the Android app and /mcp.");
                        else
                            CheckAuthorizedParty(context, origins.Value);
                        return Task.CompletedTask;
                    },
                };
            });

        // Clerk as the OAuth server for /mcp: an access token, issued for exactly that address
        services.AddAuthentication().AddJwtBearer(McpScheme);
        services.AddOptions<JwtBearerOptions>(McpScheme)
            .Configure<IOptions<ClerkOptions>, IOptions<McpOptions>>((jwt, clerk, mcp) =>
            {
                jwt.Authority = clerk.Value.Authority;
                jwt.MapInboundClaims = false;
                jwt.TokenValidationParameters.ValidTypes = [AccessTokenType, "application/" + AccessTokenType];
                jwt.TokenValidationParameters.ValidateAudience = true;
                jwt.TokenValidationParameters.ValidAudience = mcp.Value.Resource;
                jwt.TokenValidationParameters.NameClaimType = "sub";
            });

        // Clerk as the OAuth server for the Android app: an access token for the app's audience, issued to the
        // app's own client. Any Clerk OAuth client can ask for that audience, the ones /mcp registers too, so
        // the client id is what ties the token to the app.
        services.AddAuthentication().AddJwtBearer(AppScheme);
        services.AddOptions<JwtBearerOptions>(AppScheme)
            .Configure<IOptions<ClerkOptions>>((jwt, clerk) =>
            {
                jwt.Authority = clerk.Value.Authority;
                jwt.MapInboundClaims = false;
                jwt.TokenValidationParameters.ValidTypes = [AccessTokenType, "application/" + AccessTokenType];
                jwt.TokenValidationParameters.ValidateAudience = true;
                jwt.TokenValidationParameters.ValidAudience = AppAudience;
                jwt.TokenValidationParameters.NameClaimType = "sub";

                jwt.Events = new JwtBearerEvents
                {
                    // The web app's session tokens come to this scheme too on /me and /collections. They are
                    // left to the default scheme without checking them twice.
                    OnMessageReceived = context =>
                    {
                        if (!HasAccessToken(context.Request))
                            context.NoResult();
                        return Task.CompletedTask;
                    },
                    OnTokenValidated = context =>
                    {
                        CheckClient(context, clerk.Value.AndroidClientId);
                        return Task.CompletedTask;
                    },
                };
            });

        services.AddAuthorizationBuilder().AddPolicy(SignedInPolicy, policy => policy
            .AddAuthenticationSchemes(AppSchemes)
            .RequireAuthenticatedUser());

        return services;
    }

    /// <summary>
    /// Turns the token away unless it was issued to the Android app's client. Without a client id set,
    /// every token is turned away.
    /// </summary>
    public static void CheckClient(TokenValidatedContext context, string androidClientId)
    {
        var client = context.Principal?.FindFirstValue(ClientIdClaim);
        if (string.IsNullOrEmpty(androidClientId))
            context.Fail("The API has no client id for the Android app.");
        else if (!string.Equals(client, androidClientId, StringComparison.Ordinal))
            context.Fail("The token was issued to another client than the Android app.");
    }

    /// <summary>
    /// Whether the request's bearer token says it is an OAuth access token, read from its header without
    /// checking it. A token that can't be read is not one, and is the default scheme's to turn away.
    /// </summary>
    public static bool HasAccessToken(HttpRequest request)
    {
        var header = request.Headers.Authorization.ToString();
        if (!header.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase))
            return false;

        var handler = new JsonWebTokenHandler();
        var token = header["Bearer ".Length..].Trim();
        if (!handler.CanReadToken(token))
            return false;

        // CanReadToken only looks at the shape, so a header that isn't JSON still throws here
        try
        {
            return IsAccessTokenType(handler.ReadJsonWebToken(token).Typ);
        }
        catch (Exception e) when (e is ArgumentException or SecurityTokenException or System.Text.Json.JsonException or FormatException)
        {
            return false;
        }
    }

    private static bool IsAccessTokenType(string? type) =>
        string.Equals(type, AccessTokenType, StringComparison.OrdinalIgnoreCase)
        || string.Equals(type, "application/" + AccessTokenType, StringComparison.OrdinalIgnoreCase);

    /// <summary>Whether the token is an OAuth access token, which only <see cref="AppScheme"/> and <see cref="McpScheme"/> take.</summary>
    public static bool IsAccessToken(TokenValidatedContext context) =>
        context.SecurityToken is JsonWebToken token && IsAccessTokenType(token.Typ);

    /// <summary>
    /// Turns the token away unless it was issued to one of the app's origins. The audience isn't checked,
    /// so this is what ties a token to the app: one without <c>azp</c> is turned away too. Clerk sets it on
    /// every token made in a browser, which is the only place the app runs.
    /// </summary>
    public static void CheckAuthorizedParty(TokenValidatedContext context, AppOrigins origins)
    {
        var party = context.Principal?.FindFirstValue(AuthorizedPartyClaim);
        if (party is null)
            context.Fail("The token doesn't say which site it was issued to.");
        else if (!origins.Allows(party))
            context.Fail("The token was issued to a site that is not one of the app's origins.");
    }
}
