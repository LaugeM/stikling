using Microsoft.AspNetCore.Authorization;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Auth;
using Stikling.Api.Data;
using Stikling.Api.People;

namespace Stikling.Api.Collections;

/// <summary>
/// The policies for endpoints under <c>/collections/{collectionId}</c>. They check the caller's
/// membership of that collection on every request, so a viewer can't change anything even with a
/// modified app. They take the web app's session tokens and the Android app's access tokens.
/// </summary>
public static class CollectionPolicies
{
    public const string View = "collection:view";
    public const string Help = "collection:help";
    public const string Edit = "collection:edit";
    public const string Manage = "collection:manage";
    public const string Own = "collection:own";

    /// <summary>Where the handler leaves what it found about the caller, for the endpoint to read.</summary>
    private const string RightsKey = "Stikling.MemberRights";

    public static IServiceCollection AddCollectionAuthorization(this IServiceCollection services)
    {
        services.AddScoped<IAuthorizationHandler, CollectionAccessHandler>();
        services.AddAuthorizationBuilder()
            .AddPolicy(View, policy => policy.AddAuthenticationSchemes(ClerkAuthentication.AppSchemes).RequireAuthenticatedUser().AddRequirements(new CollectionAccessRequirement(CollectionRight.View)))
            .AddPolicy(Help, policy => policy.AddAuthenticationSchemes(ClerkAuthentication.AppSchemes).RequireAuthenticatedUser().AddRequirements(new CollectionAccessRequirement(CollectionRight.Help)))
            .AddPolicy(Edit, policy => policy.AddAuthenticationSchemes(ClerkAuthentication.AppSchemes).RequireAuthenticatedUser().AddRequirements(new CollectionAccessRequirement(CollectionRight.Edit)))
            .AddPolicy(Manage, policy => policy.AddAuthenticationSchemes(ClerkAuthentication.AppSchemes).RequireAuthenticatedUser().AddRequirements(new CollectionAccessRequirement(CollectionRight.Manage)))
            .AddPolicy(Own, policy => policy.AddAuthenticationSchemes(ClerkAuthentication.AppSchemes).RequireAuthenticatedUser().AddRequirements(new CollectionAccessRequirement(CollectionRight.Own)));
        return services;
    }

    /// <summary>Whether someone with this role may do what <paramref name="needed"/> allows.</summary>
    public static bool Allows(this MemberRole role, MemberRole needed) =>
        PeopleRules.Rank(role) >= PeopleRules.Rank(needed);

    internal static void SetRights(this HttpContext http, MemberRights rights) => http.Items[RightsKey] = rights;

    /// <summary>
    /// What the policy found out about the caller. Only for endpoints that have one of the
    /// collection policies, which always leave it.
    /// </summary>
    public static MemberRights Rights(this HttpContext http) =>
        http.Items[RightsKey] as MemberRights ?? throw new InvalidOperationException("The endpoint has no collection policy.");

    /// <summary>
    /// The person's rights in the collection as they are now, or null when they are no longer in it.
    /// The policy read them when the request came in, and an endpoint that changes data reads them
    /// again here after <see cref="StiklingDbContext.LockCollectionAsync"/>, since someone may have
    /// removed the person or changed their role in between.
    /// </summary>
    public static Task<MemberRights?> RightsNowAsync(this StiklingDbContext db, Guid collectionId, Guid personId) =>
        db.Memberships
            .Where(m => m.CollectionId == collectionId && m.PersonId == personId)
            .Select(m => new MemberRights(m.PersonId, m.Role, m.ManagesPeople, m.Collection.OwnerPersonId == m.PersonId))
            .SingleOrDefaultAsync();

    /// <summary>The answer when the caller lost the right they came in with while the request ran.</summary>
    public static IResult NoLongerAllowed() =>
        Results.Problem("You can't do that in this collection.", statusCode: StatusCodes.Status403Forbidden);
}

public sealed record CollectionAccessRequirement(CollectionRight Needed) : IAuthorizationRequirement;

public sealed class CollectionAccessHandler(CurrentPerson current, StiklingDbContext db)
    : AuthorizationHandler<CollectionAccessRequirement, HttpContext>
{
    protected override async Task HandleRequirementAsync(
        AuthorizationHandlerContext context, CollectionAccessRequirement requirement, HttpContext http)
    {
        // Handlers still run after RequireAuthenticatedUser has failed, so a request without a
        // valid token gets here too. It gets a 401 from that failure.
        if (context.User.Identity?.IsAuthenticated != true)
            return;

        if (!Guid.TryParse(http.GetRouteValue("collectionId") as string, out var collectionId))
            return;

        if (await current.FindAsync() is not { } person)
            return;

        var rights = await db.Memberships
            .Where(m => m.CollectionId == collectionId && m.PersonId == person.Id)
            .Select(m => new MemberRights(m.PersonId, m.Role, m.ManagesPeople, m.Collection.OwnerPersonId == m.PersonId))
            .SingleOrDefaultAsync();

        if (rights is null)
            return;

        http.SetRights(rights);
        if (rights.Allows(requirement.Needed))
            context.Succeed(requirement);
    }
}
