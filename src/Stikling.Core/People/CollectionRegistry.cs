using System.Text.Json;

namespace Stikling.Core.People;

/// <summary>One collection the person is in, as this device last heard from the server.</summary>
/// <param name="OwnerName">The owner's name, once it has been fetched with the people of the collection.</param>
/// <param name="Gone">
/// True when the server no longer lists the person in it, because someone removed them. Its database
/// stays on the device until the person removes it.
/// </param>
/// <param name="People">
/// The names of the people in the collection and of those who have left it, by person id, so the name
/// next to an entry shows offline. Only the open collection is refreshed, on each of its syncs.
/// </param>
public sealed record RegisteredCollection(
    Guid Id,
    string Name,
    CollectionRole Role,
    bool ManagesPeople,
    bool IsOwner,
    string? OwnerName = null,
    bool Gone = false,
    Dictionary<Guid, string>? People = null)
{
    public Dictionary<Guid, string> People { get; init; } = People ?? [];

    /// <summary>The person's place here, as the rules read it. A collection that is gone reads as a viewer's.</summary>
    public MemberAccess AccessFor(Guid personId) =>
        Gone ? new MemberAccess(personId, CollectionRole.Viewer, ManagesPeople: false, IsOwner: false)
            : new MemberAccess(personId, Role, ManagesPeople, IsOwner);
}

/// <summary>
/// The collections this device knows about, kept in <c>DeviceFiles</c> under <c>collections</c> and
/// refreshed from <c>GET /me</c> on every sync. It is for this device only: the server is the truth.
/// </summary>
/// <param name="MainCollectionId">The proposed collection for the main database. Sync checks it against the database before using it.</param>
public sealed record CollectionRegistry(
    Guid PersonId,
    string? PersonName,
    Guid? MainCollectionId,
    List<RegisteredCollection> Collections)
{
    /// <summary>The key in <c>DeviceFiles</c>. Each person has a registry of their own, so someone else signing in never sees or touches it.</summary>
    public static string KeyFor(Guid personId) => $"collections-{personId:D}";

    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public RegisteredCollection? Find(Guid id) => Collections.FirstOrDefault(c => c.Id == id);

    public string ToJson() => JsonSerializer.Serialize(this, Json);

    /// <summary>
    /// Reads what <see cref="ToJson"/> wrote. Null when there is nothing, or it can't be read. A null for the list
    /// or in it is left out, and the next sync fills in what is missing.
    /// </summary>
    public static CollectionRegistry? FromJson(string? text)
    {
        if (string.IsNullOrEmpty(text))
            return null;

        try
        {
            return JsonSerializer.Deserialize<CollectionRegistry>(text, Json) is { } registry
                ? registry with { Collections = [.. (registry.Collections ?? []).Where(c => c is not null)] }
                : null;
        }
        catch (JsonException)
        {
            return null;
        }
    }

    /// <summary>
    /// What is left of the list once the person's data is removed or their account deleted, or null when nothing is.
    /// A collection that still has a copy here keeps its line, since the copy may have no name of its own. The names of
    /// the people in it go.
    /// </summary>
    /// <param name="deleted">Whether the account is deleted. What stays in the main database is in no collection then, so it lends no name.</param>
    public CollectionRegistry? AfterForgetting(IEnumerable<DeviceCopy> copies, bool deleted)
    {
        var stays = copies.Where(c => c.HasData && !(deleted && c.IsMain)).Select(c => c.CollectionId).ToHashSet();
        List<RegisteredCollection> kept = [.. Collections.Where(c => stays.Contains(c.Id)).Select(c => c with { People = [] })];
        return kept.Count == 0 ? null : this with { Collections = kept };
    }

    /// <summary>
    /// Brings the registry up to date with what <c>/me</c> says.
    /// <list type="bullet">
    /// <item>A registry of another person is never merged: the caller reads the one of the person who is signed in.</item>
    /// <item>The suggested main collection is the one the database holds if the person is still in it,
    /// else the one they own, else the first. Only the database can say whether it is safe to sync.</item>
    /// <item>A collection that has left <c>/me</c> is kept as gone while it has a separate database here. Without one
    /// there is nothing to open.</item>
    /// </list>
    /// </summary>
    /// <param name="previous">The registry from before, if any.</param>
    /// <param name="mine">The collections <c>/me</c> lists, with only what it says about them.</param>
    /// <param name="storedMain">
    /// The collection the main database syncs with, read from that database even when another is open.
    /// </param>
    /// <param name="separate">
    /// The collections with a database of their own on this device. Without it, every collection but the main one is taken to have one.
    /// </param>
    public static CollectionRegistry Merge(
        CollectionRegistry? previous, Guid personId, string? personName,
        IReadOnlyList<RegisteredCollection> mine, Guid? storedMain, IReadOnlyCollection<Guid>? separate = null)
    {
        if (previous is not null && previous.PersonId != personId)
            previous = null;

        var main = (mine.FirstOrDefault(c => c.Id == storedMain)
            ?? mine.FirstOrDefault(c => c.IsOwner)
            ?? mine.FirstOrDefault())?.Id;

        var collections = new List<RegisteredCollection>();
        foreach (var c in mine)
        {
            var before = previous?.Find(c.Id);
            collections.Add(c with
            {
                Gone = false,
                OwnerName = c.OwnerName ?? (c.IsOwner ? personName : null) ?? before?.OwnerName,
                People = before?.People ?? [],
            });
        }

        bool HasSeparate(Guid id) => separate?.Contains(id) ?? id != storedMain;
        foreach (var before in previous?.Collections ?? [])
        {
            if (mine.Any(c => c.Id == before.Id) || !HasSeparate(before.Id))
                continue;
            collections.Add(before with { Gone = true });
        }

        return new CollectionRegistry(personId, personName, main, collections);
    }
}
