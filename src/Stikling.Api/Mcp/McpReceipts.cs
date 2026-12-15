using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;
using Stikling.Api.Sync;
using Stikling.Core.Models;

namespace Stikling.Api.Mcp;

/// <summary>
/// The receipt every write at <c>/mcp</c> leaves behind, and the two checks made from the receipts
/// before one more write: a person's writes in a day, and the same call twice within a few minutes.
/// </summary>
public sealed class McpReceipts(StiklingDbContext db, TimeProvider clock)
{
    public const int DailyLimit = 30;

    public static readonly TimeSpan DuplicateWindow = TimeSpan.FromMinutes(2);

    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    /// <summary>SHA-256 of the tool and its arguments, as 64 lowercase hex characters.</summary>
    public static string Hash(string tool, object arguments) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new { tool, arguments }, Json))));

    /// <summary>Null when the write may go ahead, else the sentence to answer with.</summary>
    public async Task<string?> ProblemAsync(McpCaller caller, string tool, string hash, bool again)
    {
        // Counted back from now, so a day whose midnight a clock change skips still has a start
        var startOfToday = clock.GetUtcNow() - caller.Time.GetLocalNow().TimeOfDay;
        var today = await db.McpReceipts.CountAsync(r => r.PersonId == caller.PersonId && r.CreatedAt >= startOfToday);
        if (today >= DailyLimit)
            return "Stikling takes at most 30 entries a day from this connection, and today's are used. Nothing was saved. Log the rest in the Stikling app.";

        if (again)
            return null;

        var since = clock.GetUtcNow() - DuplicateWindow;
        if (await db.McpReceipts.AnyAsync(r =>
                r.PersonId == caller.PersonId && r.Tool == tool && r.RequestHash == hash && r.CreatedAt >= since))
            return "The same entry was saved less than 2 minutes ago, so nothing new was saved. If it really happened twice, ask the person, and call again with again set to true.";
        return null;
    }

    /// <summary>Adds the receipt. It isn't saved here: the writer saves it with the records, in one transaction.</summary>
    public void Add(McpCaller caller, string tool, string hash, IReadOnlyList<WrittenRecord> written) =>
        db.McpReceipts.Add(new McpReceipt
        {
            Id = Guid.NewGuid(),
            PersonId = caller.PersonId,
            CollectionId = caller.CollectionId,
            Tool = tool,
            RequestHash = hash,
            Records = JsonSerializer.Serialize(written, Json),
            CreatedAt = clock.GetUtcNow(),
        });
}
