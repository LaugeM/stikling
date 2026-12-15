using Microsoft.Data.SqlClient;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;
using Stikling.Api.People;
using Stikling.Core.Models;

namespace Stikling.Api.Mcp;

/// <summary>Whom a call to <c>/mcp</c> is for: the person, their collection, and a clock in their time zone.</summary>
public sealed record McpCaller(Guid PersonId, Guid CollectionId, TimeProvider Time);

/// <summary>
/// Reads the caller's <see cref="McpGrant"/> on every call. A person on the allow list who has none yet
/// gets one for the collection they own, if they own exactly one. A grant that has been turned off stays
/// off and is never made again.
/// </summary>
public sealed class McpGrants(StiklingDbContext db, CurrentPerson current, IHttpContextAccessor http, TimeProvider clock)
{
    public const string DefaultTimeZone = "Europe/Copenhagen";

    /// <summary>What a tool that adds records answers when the token wasn't given <see cref="McpAccess.AppendScope"/>.</summary>
    public const string NoAppendScope =
        "This connection to Stikling may only read. To add care, disconnect Stikling, connect it again and allow it to add care.";

    /// <summary>
    /// As <see cref="FindAsync"/>, for a tool that adds records: the token also has to hold
    /// <see cref="McpAccess.AppendScope"/>. The policy on <c>/mcp</c> only needs the read scope, so each
    /// tool that writes asks for this, and nothing is read before the scope is checked.
    /// </summary>
    public async Task<(McpCaller? Caller, string? Problem)> FindForWritingAsync()
    {
        if (http.HttpContext?.User is not { } user || !McpAccess.HasScope(user, McpAccess.AppendScope))
            return (null, NoAppendScope);
        return await FindAsync();
    }

    /// <summary>The caller, or why they can't use the tools: a sentence the tool hands back.</summary>
    public async Task<(McpCaller? Caller, string? Problem)> FindAsync()
    {
        // Never made here: someone who has never opened the app has nothing to read
        if (await current.FindAsync() is not { } person)
            return (null, "Open Stikling and sign in once with this account first.");

        var grant = await db.McpGrants.SingleOrDefaultAsync(g => g.PersonId == person.Id);
        if (grant is null)
        {
            var owned = await db.Collections.Where(c => c.OwnerPersonId == person.Id).Select(c => c.Id).Take(2).ToListAsync();
            if (owned.Count != 1)
                return (null, "Stikling can't tell which collection to use for this account.");

            var now = clock.GetUtcNow();
            grant = new McpGrant
            {
                PersonId = person.Id,
                CollectionId = owned[0],
                TimeZone = DefaultTimeZone,
                Enabled = true,
                CreatedAt = now,
                UpdatedAt = now,
            };
            db.McpGrants.Add(grant);
            try
            {
                await db.SaveChangesAsync();
            }
            catch (DbUpdateException e) when (e.InnerException is SqlException { Number: 2601 or 2627 })
            {
                // Two first calls at once: the other one made it
                db.ChangeTracker.Clear();
                grant = await db.McpGrants.SingleAsync(g => g.PersonId == person.Id);
            }
        }

        if (!grant.Enabled)
            return (null, "The connection to Stikling has been turned off for this account.");

        var zone = TimeZoneInfo.TryFindSystemTimeZoneById(grant.TimeZone, out var found) ? found : TimeZoneInfo.Utc;
        return (new McpCaller(person.Id, grant.CollectionId, new ZonedClock(clock, zone)), null);
    }
}
