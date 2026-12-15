namespace Stikling.Api.Data;

/// <summary>
/// Lets a person use the connector at <c>/mcp</c> on one collection. Read on every call, so turning
/// <see cref="Enabled"/> off cuts access at once, while the access tokens ChatGPT or Claude hold are
/// still good for a day. Only kept on the server, and not a synced record.
/// </summary>
public class McpGrant
{
    public Guid PersonId { get; set; }

    /// <summary>The collection the tools read and write.</summary>
    public Guid CollectionId { get; set; }

    /// <summary>The IANA time zone the person's days go by, like <c>Europe/Copenhagen</c>.</summary>
    public required string TimeZone { get; set; }

    public bool Enabled { get; set; }

    public DateTimeOffset CreatedAt { get; set; }

    public DateTimeOffset UpdatedAt { get; set; }
}
