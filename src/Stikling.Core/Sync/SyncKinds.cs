namespace Stikling.Core.Sync;

/// <summary>
/// The kinds of record that sync, named after the stores they are kept in on the device, as
/// <see cref="RecordKinds"/> lists them. Everything belongs to a collection except
/// <see cref="Settings"/>, which belongs to the person.
/// </summary>
public static class SyncKinds
{
    public const string Settings = "settings";

    /// <summary>A photo's record. Its images travel separately, see <see cref="PhotoSyncService"/>.</summary>
    public const string Photos = "photos";

    /// <summary>An attached file's record. Its bytes travel separately, see <see cref="FileSyncService"/>.</summary>
    public const string Files = "files";

    public static readonly IReadOnlyList<string> Collection =
        [.. RecordKinds.All.Where(k => k.Owner == RecordOwner.Collection).Select(k => k.Name)];

    public static readonly IReadOnlyList<string> All =
        [.. Collection, .. RecordKinds.All.Where(k => k.Owner == RecordOwner.Person).Select(k => k.Name)];

    /// <summary>
    /// The kinds in the order a device sends them, one group after the other. Other devices make the sellers and
    /// containers they lack out of the text on plants and propagations, and once give plants the cover of the
    /// propagation they came from. A device that stopped after its plants would leave the server without the rest,
    /// and a seller another device makes then is newer than the one still waiting here.
    /// </summary>
    public static readonly IReadOnlyList<IReadOnlyList<string>> SendOrder = InSendOrder();

    private static IReadOnlyList<IReadOnlyList<string>> InSendOrder()
    {
        string[] named = [RecordKinds.Sellers.Name, RecordKinds.Pots.Name];
        string[] covers = [RecordKinds.Propagations.Name, Photos];
        return [named, covers, [.. All.Except(named).Except(covers)]];
    }

    public static bool IsCollection(string kind) => Collection.Contains(kind, StringComparer.Ordinal);

    public static bool IsKnown(string kind) => All.Contains(kind, StringComparer.Ordinal);
}
