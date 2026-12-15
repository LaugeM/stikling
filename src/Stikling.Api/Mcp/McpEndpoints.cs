using Microsoft.Extensions.Options;
using Stikling.Api.Auth;
using Stikling.Api.Sync;

namespace Stikling.Api.Mcp;

/// <summary>
/// <c>/mcp</c>: the MCP server ChatGPT and Claude connect to. It is stateless, so every call is a
/// POST that stands on its own, and the sign-in is in <see cref="McpAccess"/>.
/// </summary>
public static class McpEndpoints
{
    public const string Path = "/mcp";

    public static IServiceCollection AddStiklingMcp(this IServiceCollection services, IConfiguration config)
    {
        services.AddScoped<CollectionWriter>();
        services.AddScoped<McpReceipts>();
        services.AddMcpServer(server => server.ServerInfo = new() { Name = "Stikling", Version = "1.0.0" })
            .WithHttpTransport(options => options.Stateless = true)
            .WithTools<StiklingTools>();
        return services;
    }

    /// <summary>Maps <c>/mcp</c> when <c>Mcp:Enabled</c> is on, and nothing otherwise.</summary>
    public static void MapStiklingMcp(this WebApplication app)
    {
        if (!app.Configuration.GetValue<bool>($"{McpOptions.Section}:{nameof(McpOptions.Enabled)}"))
            return;

        app.MapMcp(Path)
            .RequireAuthorization(McpAccess.Policy)
            .WithJsonBodyLimit(16 * 1024);
    }
}
