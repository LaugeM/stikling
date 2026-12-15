namespace Stikling.Api.Data;

/// <summary>
/// One write a tool at <c>/mcp</c> made: who asked, which tool, a hash of what was asked, and the
/// records it saved with the change numbers they got. Used to warn about the same call twice within
/// a few minutes and to count a person's writes in a day. Only kept on the server, and not a synced record.
/// </summary>
public class McpReceipt
{
    public const int ToolLength = 64;
    public const int HashLength = 64;

    public Guid Id { get; set; }

    public Guid PersonId { get; set; }

    /// <summary>The collection written to. No key to it, as on <see cref="McpGrant"/>.</summary>
    public Guid CollectionId { get; set; }

    /// <summary>The tool's name, like <c>log_care</c>.</summary>
    public required string Tool { get; set; }

    /// <summary>SHA-256 of the tool's arguments as hex, so the same call again can be told apart from a new one.</summary>
    public required string RequestHash { get; set; }

    /// <summary>The records saved, as JSON: a list of kind, id and change number.</summary>
    public required string Records { get; set; }

    public DateTimeOffset CreatedAt { get; set; }
}
