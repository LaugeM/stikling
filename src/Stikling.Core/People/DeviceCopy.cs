namespace Stikling.Core.People;

/// <summary>Whose a copy is, seen from the person who is signed in.</summary>
public enum CopyOwner
{
    Yours,
    SomeoneElses,

    /// <summary>
    /// The database doesn't say: its plants were never in a collection, the account they came from is
    /// deleted, or it was last synced by a version that didn't write down whose it was.
    /// </summary>
    Unknown,
}

/// <summary>
/// One database on this device, as it describes itself. Which copies there are, whose they are and what is in
/// them is always read from the databases. The lists in localStorage belong to whoever was signed in last, so they only
/// lend a name to a copy that has none of its own.
/// </summary>
/// <param name="Id">The id in the database's name, or null for the main database.</param>
/// <param name="CollectionId">The collection it syncs with, or null when its plants aren't in one.</param>
/// <param name="PersonId">Who last synced it, or null when it doesn't say.</param>
/// <param name="Subject">The sign-in of the same person, which is known before the server has answered.</param>
/// <param name="IsOwner">Whether that person owned the collection.</param>
/// <param name="Records">How many records, photos and files it holds, deleted ones included.</param>
/// <param name="Pending">Changes in it that haven't been sent.</param>
/// <param name="Media">Photos and files in it that haven't been sent.</param>
/// <param name="OnlySettings">Nothing in it but how the app looks, which is no reason to mention it.</param>
public sealed record DeviceCopy(
    Guid? Id,
    Guid? CollectionId = null,
    Guid? PersonId = null,
    string? Subject = null,
    bool IsOwner = false,
    string? Name = null,
    string? OwnerName = null,
    string? PersonName = null,
    int Records = 0,
    int Pending = 0,
    int Media = 0,
    bool OnlySettings = false)
{
    public bool IsMain => Id is null;

    public bool HasUnsent => Pending > 0 || Media > 0;

    public bool HasData => !OnlySettings && (Records > 0 || HasUnsent);

    /// <summary>True when what is in it belongs to no collection, so no server has it, whether or not anything waits to be sent.</summary>
    public bool OnlyHere => CollectionId is null && HasData;

    public CopyOwner OwnerFor(string? subject) =>
        Subject is null ? CopyOwner.Unknown
        : Subject == subject ? CopyOwner.Yours
        : CopyOwner.SomeoneElses;

    /// <summary>
    /// What to call it, or null when it has no name. "Your plants" is only for the person whose it is. To anyone else
    /// the same collection is called after the person.
    /// </summary>
    public CollectionLabel? LabelFor(string? subject)
    {
        if (CollectionId is null || string.IsNullOrWhiteSpace(Name))
            return null;

        var yours = OwnerFor(subject) == CopyOwner.Yours;
        return CollectionNames.Label(Name, yours && IsOwner, IsOwner ? PersonName : OwnerName);
    }
}

/// <summary>What removing the data takes off this device, and what it leaves.</summary>
/// <param name="Stays">Only copies with something in them.</param>
public sealed record RemovalPlan(IReadOnlyList<DeviceCopy> Goes, IReadOnlyList<DeviceCopy> Stays)
{
    /// <summary>
    /// Those in <see cref="Goes"/> of a collection the person is no longer in, or that is deleted. They don't come back
    /// with the next sign-in, so each may be the last copy even when all of it was sent.
    /// </summary>
    public IReadOnlyList<DeviceCopy> Lost { get; init; } = [];

    /// <summary>
    /// True for nearly everyone: the copy on the screen is the only one with anything in it, and it is the
    /// person's own collection or one they are still in. Then there is nothing to tell apart.
    /// </summary>
    public bool IsJustTheOpenCopy(Guid? openId) =>
        Stays.Count == 0 && Goes.Where(c => c.HasData).All(c => c.Id == openId && c.CollectionId is not null && !Lost.Contains(c));

    /// <summary>The same, but leaving the main database where it is.</summary>
    public RemovalPlan KeepingMain() =>
        new([.. Goes.Where(c => !c.IsMain)], [.. Goes.Where(c => c.IsMain && c.HasData), .. Stays]) { Lost = [.. Lost.Where(c => !c.IsMain)] };
}

/// <summary>The one place that decides which copies the person who is signed in may list, open and remove.</summary>
public static class DeviceCopies
{
    /// <summary>
    /// The person's own copies go, and so does the open one when nobody knows whose it is, since the person can see
    /// what is in it. Somebody else's never goes, and one nobody can place is never removed on a guess.
    /// </summary>
    /// <param name="subject">The person who is signed in, or was until now.</param>
    /// <param name="openId">The open copy's <see cref="DeviceCopy.Id"/>, null for the main database.</param>
    /// <param name="registry">The person's list, or null when it isn't known. Then none is called lost.</param>
    public static RemovalPlan Removal(IEnumerable<DeviceCopy> copies, string? subject, Guid? openId, CollectionRegistry? registry = null)
    {
        List<DeviceCopy> goes = [], stays = [];
        foreach (var copy in copies)
        {
            var goesToo = copy.OwnerFor(subject) switch
            {
                CopyOwner.Yours => true,
                CopyOwner.SomeoneElses => false,
                _ => copy.Id == openId || !copy.HasData,
            };
            if (goesToo)
                goes.Add(copy);
            else if (copy.HasData)
                stays.Add(copy);
        }
        return new RemovalPlan(goes, stays)
        {
            Lost = [.. goes.Where(c => c.HasData && registry is not null && c.CollectionId is { } id && registry.Find(id) is null or { Gone: true })],
        };
    }

    /// <summary>
    /// The copies nothing else on the screen leads to, so they can be opened to look at, backed up and removed.
    /// Signed out that is every separate one. Signed in it is those that aren't in the person's list, and the
    /// main database while another is open and no row in the list opens it.
    /// </summary>
    /// <param name="registry">The person's list, or null when nobody is signed in.</param>
    public static IReadOnlyList<DeviceCopy> OutOfReach(
        IReadOnlyList<DeviceCopy> copies, CollectionRegistry? registry, string? subject, Guid? openId)
    {
        bool MainHasARow(DeviceCopy main)
        {
            if (openId is null)
                return true;
            if (main.OwnerFor(subject) == CopyOwner.SomeoneElses)
                return false;
            if (main.CollectionId is { } held && registry?.Find(held) is { Gone: false })
                return true;

            // The row of the collection the main database would sync with opens it, unless that has a copy of its own
            return registry?.MainCollectionId is { } proposed && registry.Find(proposed) is { Gone: false }
                && !copies.Any(c => c.Id == proposed && c.HasData);
        }

        return [.. copies.Where(c => c.HasData && (c.Id is { } id ? registry?.Find(id) is null : registry is not null && !MainHasARow(c)))];
    }

    /// <summary>The person behind a sign-in, when one of the copies knows them.</summary>
    public static Guid? PersonFor(IEnumerable<DeviceCopy> copies, string subject) =>
        copies.FirstOrDefault(c => c.Subject == subject && c.PersonId is not null)?.PersonId;
}
