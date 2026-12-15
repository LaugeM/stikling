namespace Stikling.Api.Mcp;

/// <summary>The <c>Mcp</c> section of the configuration: the connector for ChatGPT and Claude at <c>/mcp</c>.</summary>
public sealed class McpOptions
{
    public const string Section = "Mcp";

    /// <summary>Whether <c>/mcp</c> and its metadata are served at all. Off by default.</summary>
    public bool Enabled { get; set; }

    /// <summary>
    /// The address of <c>/mcp</c> as callers see it. An access token has to be issued for exactly this
    /// audience, and the protected resource metadata names it.
    /// </summary>
    public string Resource { get; set; } = "https://api.stikling.app/mcp";

    /// <summary>
    /// The Clerk user ids that may use the connector. Everyone else is turned away with 403 before the
    /// database is read. Set in Azure, never in the repo.
    /// </summary>
    public string[] AllowedPeople { get; set; } = [];

    public bool Allows(string? clerkUserId) =>
        clerkUserId is not null && AllowedPeople.Contains(clerkUserId, StringComparer.Ordinal);
}
