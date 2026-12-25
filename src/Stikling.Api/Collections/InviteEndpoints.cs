using Stikling.Api.Auth;
using System.Security.Cryptography;
using Microsoft.AspNetCore.WebUtilities;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Caching.Memory;
using Stikling.Api.Data;
using Stikling.Api.People;
using Stikling.Api.Sharing;
using Stikling.Api.Sync;
using Stikling.Core.Models;
using Stikling.Core.People;
using static Stikling.Api.Collections.CollectionEndpoints;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Collections;

/// <summary>
/// Invites to a collection. Someone with the right to manage people makes a link with a role. Anyone
/// with the link can see what it is for, and whoever opens it while signed in can join. The table is only kept on the server.
/// </summary>
public static class InviteEndpoints
{
    public record CreateInviteRequest(MemberRole? Role, bool ManagesPeople, string? ForName = null);

    public record InviteResponse(
        Guid Id, string? Token, MemberRole Role, bool ManagesPeople, DateTimeOffset CreatedAt, DateTimeOffset ExpiresAt, string? CreatedByName, string? ForName = null);

    public record InvitePreview(
        Guid CollectionId, string CollectionName, string? InvitedByName, MemberRole Role, bool ManagesPeople, bool AlreadyMember,
        string? OwnerName = null, int Plants = 0, int Cuttings = 0);

    public static IEndpointRouteBuilder MapInvites(this IEndpointRouteBuilder app)
    {
        var invites = app.MapGroup("/collections/{collectionId:guid}/invites").WithJsonBodyLimit(JsonBodyLimits.Small);

        invites.MapPost("", async (
            Guid collectionId, CreateInviteRequest request, HttpContext http, CurrentPerson current,
            StiklingDbContext db, TimeProvider clock, InviteTokens tokens) =>
        {
            if (request.Role is not { } role || !Enum.IsDefined(role))
                return Results.ValidationProblem(new Dictionary<string, string[]> { ["role"] = ["Choose a role."] });
            if (!PeopleRules.IsValidCombination(role, request.ManagesPeople))
                return Results.ValidationProblem(new Dictionary<string, string[]> { ["managesPeople"] = ["Only an editor can manage people."] });

            var forName = string.IsNullOrWhiteSpace(request.ForName) ? null : request.ForName.Trim();
            if (forName is not null && forName.Length > PeopleLimits.MaxInviteForNameLength)
            {
                return Results.ValidationProblem(new Dictionary<string, string[]>
                {
                    ["forName"] = [$"Who it is for can have at most {PeopleLimits.MaxInviteForNameLength} characters."],
                });
            }

            if (await current.FindAsync() is not { } person)
                return Results.NotFound();

            // The name is what the person sees on the invite, so it has to be set first
            if (string.IsNullOrWhiteSpace(person.Name))
                return Results.ValidationProblem(new Dictionary<string, string[]> { ["name"] = ["Set your name before you invite someone."] });

            var now = clock.GetUtcNow();
            return await db.RetryingAsync(async () =>
            {
                await using var transaction = await db.Database.BeginTransactionAsync();
                await db.LockCollectionAsync(collectionId);
                var state = await CollectionState.LoadAsync(db, collectionId);

                if (state.RightsOf(person.Id) is not { } caller || !caller.Allows(CollectionRight.Manage))
                    return Results.Problem("You can't do that in this collection.", statusCode: StatusCodes.Status403Forbidden);
                if (!PeopleRules.CanInvite(caller, request.ManagesPeople))
                    return Results.Problem("Only the owner can let someone manage people.", statusCode: StatusCodes.Status403Forbidden);

                var open = await db.Invites.CountAsync(i =>
                    i.CollectionId == collectionId && i.UsedAt == null && i.RevokedAt == null && i.ExpiresAt > now);
                if (open >= PeopleRules.MaxOpenInvites)
                {
                    return Results.Problem(
                        $"This collection already has {PeopleRules.MaxOpenInvites} open invites. Withdraw one to make another.",
                        statusCode: StatusCodes.Status429TooManyRequests);
                }

                var since = now.AddDays(-1);
                var recent = await db.Invites.CountAsync(i => i.CreatedBy == person.Id && i.CreatedAt > since);
                if (recent >= PeopleRules.MaxInvitesPerPersonPerDay)
                {
                    return Results.Problem(
                        $"You have made {PeopleRules.MaxInvitesPerPersonPerDay} invites today. Try again tomorrow.",
                        statusCode: StatusCodes.Status429TooManyRequests);
                }

                var token = NewToken();
                var id = Guid.NewGuid();
                var invite = new Invite
                {
                    Id = id,
                    TokenHash = InviteTokens.Hash(token),
                    TokenCiphertext = tokens.Encrypt(id, token),
                    CollectionId = collectionId,
                    Role = role,
                    ManagesPeople = request.ManagesPeople,
                    ForName = forName,
                    CreatedBy = person.Id,
                    CreatedAt = now,
                    ExpiresAt = now + PeopleRules.InviteLifetime,
                };
                db.Invites.Add(invite);
                await db.SaveChangesAsync();
                await transaction.CommitAsync();

                return Results.Created($"/collections/{collectionId}/invites/{invite.Id}", Respond(invite, token, person.Name));
            });
        })
        .RequireAuthorization(CollectionPolicies.Manage);

        invites.MapGet("", async (Guid collectionId, HttpContext http, StiklingDbContext db, TimeProvider clock, InviteTokens tokens) =>
        {
            var now = clock.GetUtcNow();

            // Only the owner gets the link of an invite that lets someone manage people, since only the owner can make one.
            // The token of one they don't get is never decrypted
            var isOwner = http.Rights().IsOwner;
            var open = await db.Invites.AsNoTracking()
                .Where(i => i.CollectionId == collectionId && i.UsedAt == null && i.RevokedAt == null && i.ExpiresAt > now)
                .OrderByDescending(i => i.CreatedAt).ThenBy(i => i.Id)
                .Select(i => new
                {
                    Invite = i,
                    CreatedByName = db.People.Where(p => p.Id == i.CreatedBy).Select(p => p.Name).FirstOrDefault(),
                })
                .ToListAsync();

            return open.Select(o => Respond(
                o.Invite, o.Invite.ManagesPeople && !isOwner ? null : tokens.Decrypt(o.Invite.Id, o.Invite.TokenCiphertext), o.CreatedByName));
        })
        .RequireAuthorization(CollectionPolicies.Manage);

        invites.MapDelete("/{inviteId:guid}", async (Guid collectionId, Guid inviteId, HttpContext http, StiklingDbContext db, TimeProvider clock) =>
            await db.RetryingAsync(async () =>
            {
                await using var transaction = await db.Database.BeginTransactionAsync();
                await db.LockCollectionAsync(collectionId);

                // Read again under the lock, since the caller may have been removed or stopped managing people since the policy looked
                var state = await CollectionState.LoadAsync(db, collectionId);
                if (state.RightsOf(http.Rights().PersonId) is not { } caller || !caller.Allows(CollectionRight.Manage))
                    return Results.Problem("You can't do that in this collection.", statusCode: StatusCodes.Status403Forbidden);

                var invite = await db.Invites.SingleOrDefaultAsync(i => i.Id == inviteId && i.CollectionId == collectionId);
                if (invite is null)
                    return Results.NotFound();

                // Only the owner makes an invite that lets someone manage people, so only the owner withdraws one
                if (!PeopleRules.CanInvite(caller, invite.ManagesPeople))
                    return Results.Problem("Only the owner can withdraw an invite to manage people.", statusCode: StatusCodes.Status403Forbidden);

                // One that is used or already withdrawn stays as it is
                if (invite.UsedAt is null && invite.RevokedAt is null)
                {
                    invite.RevokedAt = clock.GetUtcNow();
                    await db.SaveChangesAsync();
                    await transaction.CommitAsync();
                }

                return Results.NoContent();
            }))
        .RequireAuthorization(CollectionPolicies.Manage);

        // What the person who opened the link is told before they decide to join. The token is the secret, so it
        // answers without a sign-in too, and the page can say what the invite is before asking someone to sign in.
        // Signed in, it also says whether they are in already.
        app.MapGet("/invites/{token}", async (
            string token, HttpContext http, CurrentPerson current, StiklingDbContext db, TimeProvider clock, IMemoryCache cache, CancellationToken cancellation) =>
        {
            if (!LooksLikeToken(token))
                return Results.NotFound();

            // Only looked up, never made here: an address anyone can open shouldn't create accounts
            var person = http.User.Identity?.IsAuthenticated == true ? await current.FindAsync() : null;
            var hash = InviteTokens.Hash(token);
            var invite = await db.Invites.AsNoTracking().SingleOrDefaultAsync(i => i.TokenHash == hash, cancellation);
            if (invite is null || !InviteTokens.HashMatches(invite.TokenHash, hash))
                return Results.NotFound();
            if (!invite.IsOpen(clock.GetUtcNow()))
                return Gone();

            var collection = await db.Collections.Where(c => c.Id == invite.CollectionId)
                .Select(c => new { c.Name, OwnerName = db.People.Where(p => p.Id == c.OwnerPersonId).Select(p => p.Name).FirstOrDefault() })
                .SingleOrDefaultAsync(cancellation);
            // The collection was deleted a moment ago, and the invite with it
            if (collection is null)
                return Gone();
            var invitedBy = await db.People.Where(p => p.Id == invite.CreatedBy).Select(p => p.Name).SingleOrDefaultAsync(cancellation);
            var already = person is not null
                && await db.Memberships.AnyAsync(m => m.CollectionId == invite.CollectionId && m.PersonId == person.Id, cancellation);

            // Only how many there are, never names or photos. Counting reads every plant and cutting, and anyone with
            // the link can ask, so the counts are kept for a couple of minutes
            var (plantCount, cuttingCount) = await cache.GetOrCreateAsync($"invite-counts:{invite.CollectionId}", async entry =>
            {
                entry.AbsoluteExpirationRelativeToNow = CountsKeptFor;
                // The server's cache is bounded, and each entry counts as one
                entry.Size = 1;
                var plants = await LiveAsync<Plant>(db, invite.CollectionId, "plants", cancellation);
                var propagations = await LiveAsync<Propagation>(db, invite.CollectionId, "propagations", cancellation);
                return CollectionCounts.Of(plants, propagations);
            });

            return Results.Ok(new InvitePreview(
                invite.CollectionId, collection.Name, invitedBy, invite.Role, invite.ManagesPeople, already, collection.OwnerName,
                plantCount, cuttingCount));
        });

        app.MapPost("/invites/{token}/accept", async (string token, CurrentPerson current, StiklingDbContext db, TimeProvider clock) =>
        {
            if (!LooksLikeToken(token))
                return Results.NotFound();

            var person = await current.FindOrCreateAsync();
            var now = clock.GetUtcNow();

            var hash = InviteTokens.Hash(token);
            var found = await db.Invites.AsNoTracking().Where(i => i.TokenHash == hash)
                .Select(i => new { i.CollectionId, i.TokenHash }).SingleOrDefaultAsync();
            if (found is null || !InviteTokens.HashMatches(found.TokenHash, hash))
                return Results.NotFound();

            return await db.RetryingAsync(async () =>
            {
                await using var transaction = await db.Database.BeginTransactionAsync();
                await db.LockCollectionAsync(found.CollectionId);

                // Read again with the collection locked, since someone else may have just used it, or the
                // collection may have been deleted with its invites
                var invite = await db.Invites.SingleOrDefaultAsync(i => i.TokenHash == hash);
                var collection = invite is null ? null : await db.Collections.SingleOrDefaultAsync(c => c.Id == invite.CollectionId);
                if (invite is null || collection is null)
                    return Gone();
                var members = await db.Memberships.Where(m => m.CollectionId == invite.CollectionId).ToListAsync();

                // Someone who is in already isn't changed, and the invite stays open for the one it was meant for
                if (members.SingleOrDefault(m => m.PersonId == person.Id) is { } existing)
                    return Results.Ok(await SummaryAsync(db, collection, existing));

                if (!invite.IsOpen(now))
                    return Gone();

                if (string.IsNullOrWhiteSpace(person.Name))
                    return Results.ValidationProblem(new Dictionary<string, string[]> { ["name"] = ["Set your name before you join."] });

                if (members.Count >= PeopleRules.MaxMembers)
                {
                    return Results.Problem(
                        $"This collection already has {PeopleRules.MaxMembers} people.",
                        statusCode: StatusCodes.Status409Conflict,
                        extensions: new Dictionary<string, object?> { ["problem"] = "full" });
                }

                var membership = new Membership
                {
                    CollectionId = collection.Id,
                    PersonId = person.Id,
                    Role = invite.Role,
                    ManagesPeople = invite.ManagesPeople,
                    CreatedAt = now,
                };
                db.Memberships.Add(membership);
                invite.UsedBy = person.Id;
                invite.UsedAt = now;

                if (await db.FormerMembers.FindAsync(collection.Id, person.Id) is { } former)
                    db.FormerMembers.Remove(former);

                await db.SaveChangesAsync();
                await transaction.CommitAsync();

                return Results.Ok(await SummaryAsync(db, collection, membership));
            });
        })
        .RequireAuthorization()
        .WithJsonBodyLimit(JsonBodyLimits.Small);

        return app;
    }

    private static readonly TimeSpan CountsKeptFor = TimeSpan.FromMinutes(2);

    private static IResult Gone() =>
        Results.Problem("This invite has been used, withdrawn or has run out.", statusCode: StatusCodes.Status410Gone);

    private static async Task<CollectionSummary> SummaryAsync(StiklingDbContext db, Collection collection, Membership membership) =>
        new(collection.Id, collection.Name, membership.Role, membership.ManagesPeople, collection.OwnerPersonId == membership.PersonId,
            await db.People.Where(p => p.Id == collection.OwnerPersonId).Select(p => p.Name).FirstOrDefaultAsync());

    // The collection's records of one kind that aren't deleted, read as the public collection page reads them
    private static async Task<List<T>> LiveAsync<T>(StiklingDbContext db, Guid collectionId, string kind, CancellationToken cancellation) where T : Entity
    {
        var rows = await db.Records.AsNoTracking()
            .Where(r => r.CollectionId == collectionId && r.Kind == kind && r.DeletedAt == null)
            .Select(r => r.Data)
            .ToListAsync(cancellation);
        return rows.Select(SentRecord.Read<T>).OfType<T>().ToList();
    }

    private static InviteResponse Respond(Invite invite, string? token, string? createdByName) =>
        new(invite.Id, token, invite.Role, invite.ManagesPeople, invite.CreatedAt, invite.ExpiresAt, createdByName, invite.ForName);

    /// <summary>Whether it could be a token at all, so an address that can't be one never reaches the database.</summary>
    private static bool LooksLikeToken(string token) =>
        token.Length == 22 && token.All(c => char.IsAsciiLetterOrDigit(c) || c is '-' or '_');

    /// <summary>16 random bytes as base64url without padding, 22 characters that can't be guessed.</summary>
    private static string NewToken() => WebEncoders.Base64UrlEncode(RandomNumberGenerator.GetBytes(16));
}
