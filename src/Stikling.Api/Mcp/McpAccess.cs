using System.Security.Claims;
using Microsoft.AspNetCore.Authorization;
using Microsoft.Extensions.Options;
using ModelContextProtocol.AspNetCore.Authentication;
using ModelContextProtocol.Authentication;
using Stikling.Api.Auth;

namespace Stikling.Api.Mcp;

/// <summary>
/// Who may call <c>/mcp</c>. Clerk is the OAuth server: ChatGPT or Claude sign the person in there and
/// get an access token for <see cref="McpOptions.Resource"/>, which <see cref="ClerkAuthentication.McpScheme"/>
/// checks. The MCP SDK's own scheme answers a call without a token with a 401 that says where the
/// protected resource metadata is, and serves that metadata. Then the policy needs the read scope and
/// a Clerk user id in <see cref="McpOptions.AllowedPeople"/>, before anything reads the database.
/// </summary>
public static class McpAccess
{
    /// <summary>The scheme that challenges and serves the metadata. It authenticates through <see cref="ClerkAuthentication.McpScheme"/>.</summary>
    public const string Scheme = McpAuthenticationDefaults.AuthenticationScheme;

    /// <summary>The policy on <c>/mcp</c>.</summary>
    public const string Policy = "mcp";

    /// <summary>Lets the tools read plants and care.</summary>
    public const string ReadScope = "plants:read";

    /// <summary>Lets the tools add care entries and pest treatments. Each tool that writes checks it, through <see cref="McpGrants.FindForWritingAsync"/>.</summary>
    public const string AppendScope = "care:append";

    public static IServiceCollection AddMcpAccess(this IServiceCollection services)
    {
        services.AddOptions<McpOptions>().BindConfiguration(McpOptions.Section);

        services.AddAuthentication().AddMcp(Scheme, "MCP", _ => { });
        services.AddOptions<McpAuthenticationOptions>(Scheme)
            .Configure<IOptions<ClerkOptions>, IOptions<McpOptions>>((options, clerk, mcp) =>
            {
                options.ForwardAuthenticate = ClerkAuthentication.McpScheme;
                options.ResourceMetadata = new ProtectedResourceMetadata
                {
                    Resource = mcp.Value.Resource,
                    AuthorizationServers = [clerk.Value.Authority],
                    ScopesSupported = [ReadScope, AppendScope],
                    BearerMethodsSupported = ["header"],
                    ResourceName = "Stikling",
                };
            });

        services.AddAuthorizationBuilder().AddPolicy(Policy, policy => policy
            .AddAuthenticationSchemes(Scheme)
            .RequireAuthenticatedUser()
            .RequireAssertion(context =>
                HasScope(context.User, ReadScope)
                && context.Resource is HttpContext http
                && http.RequestServices.GetRequiredService<IOptions<McpOptions>>().Value.Allows(context.User.FindFirstValue("sub"))));

        services.AddScoped<McpGrants>();
        return services;
    }

    /// <summary>Whether the token's <c>scope</c> claim, a list split by spaces, holds the scope.</summary>
    public static bool HasScope(ClaimsPrincipal user, string scope) =>
        user.FindAll("scope")
            .SelectMany(claim => claim.Value.Split(' ', StringSplitOptions.RemoveEmptyEntries))
            .Contains(scope, StringComparer.Ordinal);
}
