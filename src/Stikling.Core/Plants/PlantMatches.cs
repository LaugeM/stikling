using Stikling.Core.Models;

namespace Stikling.Core.Plants;

/// <summary>Finds the plants in the collection that look like the one being added,
/// so a second one is only added on purpose.</summary>
public static class PlantMatches
{
    /// <summary>Plants still in the collection with the same nickname, or the same genus, species
    /// and cultivar. Case and spaces at the ends don't count. A name with no genus only matches
    /// on the nickname, since a lone species or cultivar says too little.</summary>
    public static IReadOnlyList<Plant> SameName(Plant draft, IEnumerable<Plant> plants) =>
        plants
            .Where(p => p.Id != draft.Id && !p.IsDeleted && p.InCollection)
            .Where(p => SameNickname(p, draft) || SameBotanicalName(p, draft))
            .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .ToList();

    /// <summary>Plants that died with the same name as the draft, by the same rules as <see cref="SameName"/>,
    /// so someone can look at what went wrong before buying the same plant again.</summary>
    public static IReadOnlyList<Plant> DiedBefore(Plant draft, IEnumerable<Plant> plants) =>
        plants
            .Where(p => p.Id != draft.Id && !p.IsDeleted && p.ReallyDied)
            .Where(p => SameNickname(p, draft) || SameBotanicalName(p, draft))
            .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .ToList();

    /// <summary>Plants with the same name by the same rules as <see cref="SameName"/>, whatever their
    /// status, so a list read in again finds the plants that died or left as well.</summary>
    public static IReadOnlyList<Plant> SameNameEver(Plant draft, IEnumerable<Plant> plants) =>
        plants
            .Where(p => p.Id != draft.Id && !p.IsDeleted)
            .Where(p => SameNickname(p, draft) || SameBotanicalName(p, draft))
            .ToList();

    /// <summary>Plants that left and were marked as not to get again, with the same name as the draft by the
    /// same rules as <see cref="DiedBefore"/>, so someone is reminded before getting one again.</summary>
    public static IReadOnlyList<Plant> WouldNotGetAgain(Plant draft, IEnumerable<Plant> plants) =>
        WouldNotGetAgain(plants, p => p.Id != draft.Id, draft.Nickname, draft.Genus, draft.KnownSpecies, draft.Cultivar, draft.NameQualifier, draft.NameNote);

    /// <summary>The same for a wish: its name is the nickname, and its genus, species, cultivar, qualifier and
    /// note are the botanical name.</summary>
    public static IReadOnlyList<Plant> WouldNotGetAgain(Wish wish, IEnumerable<Plant> plants) =>
        WouldNotGetAgain(plants, _ => true, wish.Name, wish.Genus, wish.KnownSpecies, wish.Cultivar, wish.NameQualifier, wish.NameNote);

    private static IReadOnlyList<Plant> WouldNotGetAgain(
        IEnumerable<Plant> plants, Func<Plant, bool> other,
        string? nickname, string? genus, string? knownSpecies, string? cultivar, NameQualifier? qualifier, string? note) =>
        plants
            .Where(p => other(p) && !p.IsDeleted && p.ShowsGetAgain && p.GetAgain == GetAgainAnswer.No)
            .Where(p => SameNickname(p.Nickname, nickname) || SameBotanicalName(p, genus, knownSpecies, cultivar, qualifier, note))
            .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .ToList();

    private static bool SameNickname(Plant a, Plant b) => SameNickname(a.Nickname, b.Nickname);

    private static bool SameNickname(string? a, string? b) =>
        Clean(b) is { } nickname && nickname == Clean(a);

    private static bool SameBotanicalName(Plant a, Plant b) =>
        SameBotanicalName(a, b.Genus, b.KnownSpecies, b.Cultivar, b.NameQualifier, b.NameNote);

    private static bool SameBotanicalName(Plant a, string? genus, string? knownSpecies, string? cultivar, NameQualifier? qualifier, string? note) =>
        Clean(genus) is { } g && g == Clean(a.Genus)
        && Clean(a.KnownSpecies) == Clean(knownSpecies)
        && Clean(a.Cultivar) == Clean(cultivar)
        && a.NameQualifier == qualifier
        && Clean(a.NameNote) == Clean(note);

    private static string? Clean(string? name) =>
        string.IsNullOrWhiteSpace(name) ? null : name.Trim().ToLowerInvariant();
}
