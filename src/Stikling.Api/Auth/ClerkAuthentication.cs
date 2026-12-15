using System.Security.Claims;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.Extensions.Options;
using Microsoft.IdentityModel.JsonWebTokens;
using Stikling.Api.Mcp;

namespace Stikling.Api.Auth;

/// <summary>
/// Checks Clerk's session tokens with ASP.NET Core's own JWT bearer authentication. Clerk
/// publishes an OpenID configuration at its Frontend API URL, so the issuer and signing keys
/// come from there, and the only Clerk-specific part is the <c>azp</c> check.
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
                    OnTokenValidated = context =>
                    {
                        if (IsAccessToken(context))
                            context.Fail("An OAuth access token is only for /mcp.");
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

        return services;
    }

    /// <summary>Whether the token is an OAuth access token, which only <see cref="McpScheme"/> takes.</summary>
    public static bool IsAccessToken(TokenValidatedContext context) =>
        context.SecurityToken is JsonWebToken token
        && (string.Equals(token.Typ, AccessTokenType, StringComparison.OrdinalIgnoreCase)
            || string.Equals(token.Typ, "application/" + AccessTokenType, StringComparison.OrdinalIgnoreCase));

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
