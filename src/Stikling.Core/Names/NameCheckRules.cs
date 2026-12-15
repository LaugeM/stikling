using Stikling.Core.Models;

namespace Stikling.Core.Names;

/// <summary>What a plant's name checks say: the checks themselves and whether its name is still unsure.</summary>
/// <param name="PlantId">The plant the checks are of.</param>
/// <param name="NeedsChecking">True while the name is cf., aff. or sp., which is when another check makes sense.</param>
/// <param name="Checks">The checks, the latest first.</param>
public sealed record NameCheckHistory(Guid PlantId, bool NeedsChecking, IReadOnlyList<NameCheck> Checks)
{
    /// <summary>The last check, which is when and how the plant says it was last checked. Null when it never was.</summary>
    public NameCheck? Latest => Checks.Count > 0 ? Checks[0] : null;
}

/// <summary>
/// The name check rules, kept apart from the records so they can be tested on their own: which names
/// can be checked, and the order the checks read in. None of it changes a record.
/// </summary>
public static class NameChecks
{
    /// <summary>
    /// Whether a name is unsure enough to be checked: cf., aff. or sp. A name that is lost is left
    /// out, since there is nothing to check it against, and a sure name is never checked.
    /// </summary>
    public static bool NeedsChecking(NameQualifier? qualifier) =>
        qualifier is NameQualifier.Cf or NameQualifier.Aff or NameQualifier.Sp;

    /// <summary>
    /// The plant's checks, the latest first: by the day it was checked, then the one made last, then
    /// the id, so two devices checking the same plant on the same day agree. Deleted ones are left
    /// out, and so are the checks of other plants.
    /// </summary>
    public static IReadOnlyList<NameCheck> For(IEnumerable<NameCheck> all, Guid plantId) =>
        [.. all
            .Where(c => !c.IsDeleted && c.PlantId == plantId)
            .OrderByDescending(c => c.CheckedOn)
            .ThenByDescending(c => c.CreatedAt)
            .ThenByDescending(c => c.Id)];
}
